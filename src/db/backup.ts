import {
  strFromU8,
  strToU8,
  Unzip,
  UnzipInflate,
  Zip,
  ZipDeflate,
  ZipPassThrough,
} from 'fflate';
import { z } from 'zod';
import { SCHEMA_VERSION } from '@/app/version';
import { formatProductCode } from '@/domain/codes';
import { fa } from '@/i18n/fa';
import { db, ensureDefaults, type PlascoDb } from './dexie';
import { rebuildStockLevels } from './rebuild';
import { getSettings, setSettings } from './repos';
import type { ID, Product } from './types';
import { BackupCryptoError, decryptBackup, encryptBackup, isEncryptedBackup } from './backupCrypto';

export class BackupInvalidError extends Error {
  constructor(readonly detail?: string) {
    super('BackupInvalid');
    this.name = 'BackupInvalidError';
  }
}

/**
 * Export and restore share these caps. A 5,000-product shop with two photos per
 * product stays well inside them (the phone resizes a full photo to 800 px).
 * They are deliberately larger than the old 512 MB total: a real catalogue
 * could not be restored at that size even though the app happily wrote it.
 */
export const MAX_BACKUP_FILE_BYTES = 1024 * 1024 * 1024;
export const MAX_DATA_JSON_BYTES = 64 * 1024 * 1024;
export const MAX_PHOTO_ENTRY_BYTES = 16 * 1024 * 1024;
export const MAX_PHOTO_TOTAL_BYTES = 1024 * 1024 * 1024;
export const MAX_PHOTO_ENTRIES = 40_000;
const ZIP_CHUNK_BYTES = 512 * 1024;

const base = {
  id: z.string(),
  createdAt: z.number(),
  updatedAt: z.number(),
  deletedAt: z.number().optional(),
};

const brandSchema = z.object({
  ...base,
  name: z.string(),
  nameN: z.string(),
  phone: z.string().optional(),
  repName: z.string().optional(),
  note: z.string().optional(),
});

const categorySchema = z.object({ ...base, name: z.string(), nameN: z.string(), sort: z.number() });
const locationSchema = z.object({ ...base, name: z.string(), sort: z.number() });

const productSchema = z.object({
  ...base,
  code: z.string(),
  name: z.string(),
  variant: z.string().optional(),
  family: z.string().optional(),
  nameN: z.string(),
  brandId: z.string().optional(),
  categoryId: z.string().optional(),
  barcodes: z.array(z.string()),
  packLabel: z.string(),
  packSize: z.number(),
  buyPrice: z.number(),
  retailPrice: z.number(),
  wholesalePrice: z.number().optional(),
  minStock: z.number().optional(),
  note: z.string().optional(),
  active: z.boolean(),
});

const movementSchema = z.object({
  ...base,
  productId: z.string(),
  locationId: z.string(),
  type: z.enum([
    'initial',
    'receive',
    'sale',
    'return_in',
    'return_out',
    'adjust',
    'count',
    'transfer_out',
    'transfer_in',
    'damage',
  ]),
  qty: z.number(),
  unitCost: z.number().optional(),
  unitPrice: z.number().optional(),
  refId: z.string().optional(),
  undoOf: z.string().optional(),
  note: z.string().optional(),
  at: z.number(),
});

const stockLevelSchema = z.object({
  productId: z.string(),
  locationId: z.string(),
  qty: z.number(),
  bin: z.string().optional(),
  updatedAt: z.number(),
});

const priceChangeSchema = z.object({
  id: z.string(),
  productId: z.string(),
  field: z.enum(['buy', 'retail', 'wholesale']),
  oldValue: z.number(),
  newValue: z.number(),
  at: z.number(),
  reason: z.string().optional(),
});

const stockTakeSchema = z.object({
  ...base,
  locationId: z.string(),
  status: z.enum(['open', 'applied', 'cancelled']),
  appliedAt: z.number().optional(),
  note: z.string().optional(),
});

const stockTakeItemSchema = z.object({
  id: z.string(),
  stockTakeId: z.string(),
  productId: z.string(),
  counted: z.number(),
  systemQtyAtCount: z.number(),
  at: z.number(),
});

const settingsSchema = z.object({ key: z.string(), value: z.unknown() });

export const backupSchema = z.object({
  schemaVersion: z.number().int().min(1),
  exportedAt: z.number(),
  tables: z.object({
    brands: z.array(brandSchema),
    categories: z.array(categorySchema),
    locations: z.array(locationSchema),
    products: z.array(productSchema),
    stockLevels: z.array(stockLevelSchema),
    movements: z.array(movementSchema),
    priceChanges: z.array(priceChangeSchema),
    stockTakes: z.array(stockTakeSchema),
    stockTakeItems: z.array(stockTakeItemSchema),
    settings: z.array(settingsSchema),
  }),
});

export type BackupData = z.infer<typeof backupSchema>;

export interface BackupSummary {
  products: number;
  movements: number;
  photos: number;
  bytes: number;
}

export interface BackupOptions {
  /** Optional password; the archive becomes a PLSCENC1 envelope. */
  password?: string;
}

function isPhotoEntry(name: string): boolean {
  return name.startsWith('photos/');
}

function concat(chunks: readonly Uint8Array[], total: number): Uint8Array {
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.length;
  }
  return out;
}

async function blobToBytes(blob: Blob): Promise<Uint8Array> {
  if (typeof blob.arrayBuffer === 'function') return new Uint8Array(await blob.arrayBuffer());
  return new Promise<Uint8Array>((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(new Uint8Array(reader.result as ArrayBuffer));
    reader.onerror = () => reject(new BackupInvalidError('read-failed'));
    reader.readAsArrayBuffer(blob);
  });
}

/** Size of a stored photo without copying its bytes. */
function photoSize(value: unknown): number {
  if (typeof Blob !== 'undefined' && value instanceof Blob) return value.size;
  if (ArrayBuffer.isView(value)) return value.byteLength;
  if (value instanceof ArrayBuffer) return value.byteLength;
  throw new BackupInvalidError('photo-unreadable');
}

function photoChunks(value: Blob | Uint8Array): AsyncGenerator<Uint8Array> {
  if (!(typeof Blob !== 'undefined' && value instanceof Blob)) {
    const bytes = value as Uint8Array;
    return (async function* () {
      if (bytes.byteLength === 0) {
        yield new Uint8Array(0);
        return;
      }
      for (let offset = 0; offset < bytes.byteLength; offset += ZIP_CHUNK_BYTES) {
        yield bytes.subarray(offset, Math.min(bytes.byteLength, offset + ZIP_CHUNK_BYTES));
      }
    })();
  }
  return (async function* () {
    if (value.size === 0) return;
    for (let offset = 0; offset < value.size; offset += ZIP_CHUNK_BYTES) {
      yield await blobToBytes(value.slice(offset, Math.min(value.size, offset + ZIP_CHUNK_BYTES)));
    }
  })();
}

interface ZipEntry {
  name: string;
  data: Uint8Array | Blob;
  /** JPEGs are already compressed; the JSON gets deflate. */
  compress: boolean;
}

/** Writes the ZIP in bounded chunks and returns a composite Blob. */
async function zipEntries(entries: readonly ZipEntry[]): Promise<Blob> {
  return new Promise<Blob>((resolve, reject) => {
    const parts: BlobPart[] = [];
    let total = 0;
    let settled = false;
    const fail = (error: unknown) => {
      if (settled) return;
      settled = true;
      reject(
        error instanceof BackupInvalidError
          ? error
          : new BackupInvalidError(error instanceof Error ? error.message : 'zip-failed'),
      );
    };
    const zip = new Zip((error, chunk, final) => {
      if (settled) return;
      if (error) {
        fail(error);
        return;
      }
      total += chunk.length;
      if (total > MAX_BACKUP_FILE_BYTES) {
        zip.terminate();
        fail(new BackupInvalidError('backup-too-large'));
        return;
      }
      parts.push(chunk);
      if (final) {
        settled = true;
        resolve(new Blob(parts, { type: 'application/zip' }));
      }
    });

    void (async () => {
      try {
        for (const entry of entries) {
          const stream = entry.compress
            ? new ZipDeflate(entry.name, { level: 6 })
            : new ZipPassThrough(entry.name);
          zip.add(stream);
          // `instanceof Uint8Array` can fail across realms (jsdom's test
          // environment is one), so treat anything that is not a Blob as bytes.
          if (!(typeof Blob !== 'undefined' && entry.data instanceof Blob)) {
            const bytes = entry.data as Uint8Array;
            if (bytes.byteLength === 0) {
              stream.push(new Uint8Array(0), true);
              continue;
            }
            for (let offset = 0; offset < bytes.byteLength; offset += ZIP_CHUNK_BYTES) {
              const end = Math.min(bytes.byteLength, offset + ZIP_CHUNK_BYTES);
              stream.push(bytes.subarray(offset, end), end >= bytes.byteLength);
            }
          } else {
            // Stream a stored photo in slices: the whole 800 px JPEG never has
            // to be copied into one big Uint8Array.
            for await (const chunk of photoChunks(entry.data)) {
              stream.push(chunk, false);
            }
            // fflate treats a zero-length final push as the end of the file.
            stream.push(new Uint8Array(0), true);
          }
        }
        zip.end();
      } catch (error) {
        zip.terminate();
        fail(error);
      }
    })();
  });
}

interface OpenedBackup {
  data: BackupData;
  photos: Map<ID, { thumb?: Blob; full?: Blob }>;
}

/**
 * Streams the ZIP from the input Blob, enforcing decompressed limits while the
 * archive is read. Photo entries become Blobs, so restore does not have to hold
 * one giant Uint8Array per photo.
 */
async function openBackup(file: Blob, options: BackupOptions = {}): Promise<OpenedBackup> {
  let archive = file;
  if (await isEncryptedBackup(file)) {
    if (!options.password) throw new BackupInvalidError('password-required');
    if (file.size > MAX_BACKUP_FILE_BYTES + 1024 * 1024) {
      throw new BackupInvalidError('backup-too-large');
    }
    try {
      archive = await decryptBackup(file, options.password);
    } catch (error) {
      if (error instanceof BackupCryptoError) throw new BackupInvalidError(error.code);
      throw new BackupInvalidError(error instanceof Error ? error.message : 'decrypt-failed');
    }
  }
  if (archive.size > MAX_BACKUP_FILE_BYTES) throw new BackupInvalidError('backup-too-large');

  const dataChunks: Uint8Array[] = [];
  let dataBytes = 0;
  let sawData = false;
  let photoEntries = 0;
  let photoBytes = 0;
  const photos = new Map<ID, { thumb?: Blob; full?: Blob }>();
  let failure: BackupInvalidError | null = null;
  const fail = (error: unknown) => {
    if (failure) return;
    failure =
      error instanceof BackupInvalidError
        ? error
        : new BackupInvalidError(error instanceof Error ? error.message : 'invalid-archive');
  };

  const unzip = new Unzip((entry) => {
    if (failure) return;
    const name = entry.name;
    const isData = name === 'data.json';
    const isPhoto = isPhotoEntry(name);
    if (!isData && !isPhoto) return; // ignore unrelated members
    if (isPhoto) {
      photoEntries += 1;
      if (photoEntries > MAX_PHOTO_ENTRIES) {
        fail(new BackupInvalidError('too-many-photos'));
        return;
      }
    }
    let bytes = 0;
    let chunks: Uint8Array[] = [];
    entry.ondata = (readError, chunk, final) => {
      if (failure) return;
      if (readError) {
        fail(readError);
        return;
      }
      bytes += chunk.length;
      if (isData) {
        if (bytes > MAX_DATA_JSON_BYTES) {
          fail(new BackupInvalidError('data-json-too-large'));
          return;
        }
      } else {
        if (bytes > MAX_PHOTO_ENTRY_BYTES) {
          fail(new BackupInvalidError('photo-too-large'));
          return;
        }
        photoBytes += chunk.length;
        if (photoBytes > MAX_PHOTO_TOTAL_BYTES) {
          fail(new BackupInvalidError('photos-too-large'));
          return;
        }
      }
      chunks.push(chunk);
      if (!final) return;
      if (isData) {
        if (sawData) {
          fail(new BackupInvalidError('duplicate-data-json'));
          return;
        }
        sawData = true;
        dataChunks.push(...chunks);
        dataBytes = bytes;
        chunks = [];
        return;
      }
      const match = /^photos\/(.+)-(thumb|full)\.jpg$/.exec(name);
      if (!match) return;
      const [, productId, kind] = match as unknown as [string, string, 'thumb' | 'full'];
      const photo = photos.get(productId) ?? {};
      photo[kind] = new Blob(chunks as unknown as BlobPart[], { type: 'image/jpeg' });
      photos.set(productId, photo);
    };
    try {
      entry.start();
    } catch (readError) {
      fail(readError);
    }
  });
  unzip.register(UnzipInflate);

  try {
    for (let offset = 0; offset < archive.size; offset += ZIP_CHUNK_BYTES) {
      if (failure) break;
      const end = Math.min(archive.size, offset + ZIP_CHUNK_BYTES);
      const chunk = await blobToBytes(archive.slice(offset, end));
      unzip.push(chunk, end >= archive.size);
    }
  } catch (error) {
    fail(error);
  }
  if (failure) throw failure;
  if (!sawData) throw new BackupInvalidError('data.json missing');

  let parsed: unknown;
  try {
    parsed = JSON.parse(strFromU8(concat(dataChunks, dataBytes)));
  } catch (error) {
    throw new BackupInvalidError(error instanceof Error ? error.message : 'bad json');
  }
  const result = backupSchema.safeParse(parsed);
  if (!result.success) throw new BackupInvalidError(result.error.issues[0]?.message);
  if (result.data.schemaVersion > SCHEMA_VERSION) {
    throw new BackupInvalidError(
      fa.importexport.backupNewer.replace('{version}', String(result.data.schemaVersion)),
    );
  }
  return { data: result.data, photos };
}

/** ZIP containing data.json plus photos/<productId>-thumb.jpg / -full.jpg. */
export async function createBackup(
  target: PlascoDb = db,
  options: BackupOptions = {},
): Promise<{ blob: Blob; summary: BackupSummary }> {
  const [
    brands,
    categories,
    locations,
    products,
    stockLevels,
    movements,
    priceChanges,
    stockTakes,
    stockTakeItems,
    settings,
    photos,
  ] = await Promise.all([
    target.brands.toArray(),
    target.categories.toArray(),
    target.locations.toArray(),
    target.products.toArray(),
    target.stockLevels.toArray(),
    target.movements.toArray(),
    target.priceChanges.toArray(),
    target.stockTakes.toArray(),
    target.stockTakeItems.toArray(),
    target.settings.toArray(),
    target.photos.toArray(),
  ]);

  const data: BackupData = {
    schemaVersion: SCHEMA_VERSION,
    exportedAt: Date.now(),
    tables: {
      brands,
      categories,
      locations,
      products,
      stockLevels,
      movements,
      priceChanges,
      stockTakes,
      stockTakeItems,
      settings,
    },
  };

  const dataBytes = strToU8(JSON.stringify(data));
  if (dataBytes.byteLength > MAX_DATA_JSON_BYTES) {
    throw new BackupInvalidError('data-json-too-large');
  }

  // Preflight the photo caps before writing anything: an archive that restore
  // would refuse must never be handed to the user as a successful backup.
  if (photos.length * 2 > MAX_PHOTO_ENTRIES) throw new BackupInvalidError('too-many-photos');
  let totalPhotoBytes = 0;
  for (const photo of photos) {
    const thumb = photoSize(photo.thumb);
    const full = photoSize(photo.full);
    if (thumb > MAX_PHOTO_ENTRY_BYTES || full > MAX_PHOTO_ENTRY_BYTES) {
      throw new BackupInvalidError('photo-too-large');
    }
    totalPhotoBytes += thumb + full;
    if (totalPhotoBytes > MAX_PHOTO_TOTAL_BYTES) {
      throw new BackupInvalidError('photos-too-large');
    }
  }

  const entries: ZipEntry[] = [{ name: 'data.json', data: dataBytes, compress: true }];
  for (const photo of photos) {
    entries.push({
      name: `photos/${photo.productId}-thumb.jpg`,
      data: photo.thumb as unknown as Blob | Uint8Array,
      compress: false,
    });
    entries.push({
      name: `photos/${photo.productId}-full.jpg`,
      data: photo.full as unknown as Blob | Uint8Array,
      compress: false,
    });
  }

  const zipped = await zipEntries(entries);
  let blob = zipped;
  if (options.password) {
    try {
      blob = await encryptBackup(zipped, options.password);
    } catch (error) {
      // Encryption failures use the same readable codes as restore, so the UI
      // can explain "this browser has no secure crypto" instead of a raw name.
      if (error instanceof BackupCryptoError) throw new BackupInvalidError(error.code);
      throw new BackupInvalidError(error instanceof Error ? error.message : 'encrypt-failed');
    }
  }
  return {
    blob,
    summary: {
      products: products.length,
      movements: movements.length,
      photos: photos.length,
      bytes: blob.size,
    },
  };
}

export async function readBackup(
  file: Blob,
  options: BackupOptions = {},
): Promise<{
  data: BackupData;
  photos: Map<ID, { thumb?: Uint8Array; full?: Uint8Array }>;
}> {
  const opened = await openBackup(file, options);
  const photos = new Map<ID, { thumb?: Uint8Array; full?: Uint8Array }>();
  for (const [productId, kinds] of opened.photos) {
    photos.set(productId, {
      thumb: kinds.thumb ? await blobToBytes(kinds.thumb) : undefined,
      full: kinds.full ? await blobToBytes(kinds.full) : undefined,
    });
  }
  return { data: opened.data, photos };
}

/** Stable JSON so equal timestamps resolve the same way on every device. */
function stableStringify(value: unknown): string {
  if (value === undefined) return 'null';
  if (value === null || typeof value !== 'object') return JSON.stringify(value) ?? 'null';
  if (Array.isArray(value)) return `[${value.map((item) => stableStringify(item)).join(',')}]`;
  const entries = Object.entries(value as Record<string, unknown>)
    .filter(([, item]) => item !== undefined)
    .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
  return `{${entries
    .map(([key, item]) => `${JSON.stringify(key)}:${stableStringify(item)}`)
    .join(',')}}`;
}

/** Merge rule shared with Android: newer wins, equal timestamps use a stable tie. */
function shouldReplace<T extends { updatedAt?: number }>(existing: T, incoming: T): boolean {
  const before = existing.updatedAt ?? 0;
  const after = incoming.updatedAt ?? 0;
  if (before !== after) return after > before;
  return stableStringify(incoming) > stableStringify(existing);
}

async function mergeTable<T extends { id: string; updatedAt?: number }>(
  table: { get: (id: string) => Promise<T | undefined>; put: (row: T) => Promise<unknown> },
  rows: readonly T[],
): Promise<number> {
  let written = 0;
  for (const row of rows) {
    const existing = await table.get(row.id);
    if (!existing || shouldReplace(existing, row)) {
      await table.put(row);
      written += 1;
    }
  }
  return written;
}

export interface RestoreResult {
  mode: 'replace' | 'merge';
  products: number;
  movements: number;
  /** Incoming products whose code was already taken by another id. */
  renumbered: number;
  /** Duplicate barcode claims removed by the deterministic owner rule. */
  barcodeConflicts: number;
}

/**
 * One barcode can only point at one live product. The smallest product id keeps
 * it; every other claimant loses it and gets `max(updatedAt)+1`, so both
 * devices converge on the same owner even when they merge each other's files.
 */
async function resolveBarcodeConflicts(target: PlascoDb): Promise<number> {
  const products = (await target.products.toArray()).filter((row) => !row.deletedAt);
  const sorted = [...products].sort((a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
  const updates = new Map<ID, Product>();
  const originalAt = new Map(products.map((row) => [row.id, row.updatedAt ?? 0]));
  let conflicts = 0;

  for (const product of sorted) {
    const unique = [...new Set(product.barcodes)];
    if (unique.length !== product.barcodes.length) {
      const row = { ...product, barcodes: unique };
      updates.set(product.id, row);
      conflicts += product.barcodes.length - unique.length;
    }
  }

  const claims = new Map<string, Product[]>();
  for (const product of sorted) {
    const row = updates.get(product.id) ?? product;
    for (const barcode of row.barcodes) {
      const list = claims.get(barcode) ?? [];
      list.push(row);
      claims.set(barcode, list);
    }
  }

  for (const [barcode, claimants] of claims) {
    if (claimants.length < 2) continue;
    // Snapshot timestamps before any loser is bumped so the result does not
    // depend on barcode iteration order; Android follows the same rule.
    const maxAt = Math.max(...claimants.map((row) => originalAt.get(row.id) ?? 0));
    for (const loser of claimants.slice(1)) {
      const row = updates.get(loser.id) ?? { ...loser, barcodes: [...loser.barcodes] };
      const before = row.barcodes.length;
      row.barcodes = row.barcodes.filter((item) => item !== barcode);
      conflicts += before - row.barcodes.length;
      row.updatedAt = Math.max(row.updatedAt ?? 0, maxAt + 1);
      updates.set(loser.id, row);
    }
  }

  for (const row of updates.values()) await target.products.put(row);
  return conflicts;
}

/**
 * Merges products while protecting the unique `&code` index.
 * Two devices assign `P-00001` independently, so a merge must renumber the
 * incoming row instead of failing the whole transaction.
 */
async function mergeProductsRenumbering(
  target: PlascoDb,
  incoming: readonly Product[],
): Promise<{ renumbered: number; barcodeConflicts: number }> {
  const byCode = new Map((await target.products.toArray()).map((row) => [row.code, row.id]));
  let nextNo = (await getSettings(target)).nextProductNo;
  let renumbered = 0;

  for (const row of incoming) {
    const existing = await target.products.get(row.id);
    // Decide the skip before touching the code map: a row this device already
    // has newer must not reserve a code or advance the sequence.
    if (existing && !shouldReplace(existing, row)) continue;

    const clash = byCode.get(row.code);
    let code = row.code;
    if (clash && clash !== row.id) {
      // The generated code can itself be taken (two devices reach the same
      // range), so keep advancing until a free one is found.
      while (byCode.has(formatProductCode(nextNo))) nextNo += 1;
      code = formatProductCode(nextNo);
      nextNo += 1;
      renumbered += 1;
    }
    if (existing && existing.code !== code) byCode.delete(existing.code);
    byCode.set(code, row.id);

    if (!existing) {
      await target.products.add({ ...row, code });
      continue;
    }
    await target.products.put({ ...row, code });
  }

  if (renumbered > 0) await setSettings({ nextProductNo: nextNo }, target);
  const barcodeConflicts = await resolveBarcodeConflicts(target);
  return { renumbered, barcodeConflicts };
}

export async function restoreBackup(
  file: Blob,
  mode: 'replace' | 'merge',
  target: PlascoDb = db,
  options: BackupOptions = {},
): Promise<RestoreResult> {
  const { data, photos } = await openBackup(file, options);
  const t = data.tables;
  let renumbered = 0;
  let barcodeConflicts = 0;

  if (mode === 'replace') {
    await target.transaction(
      'rw',
      [
        target.brands,
        target.categories,
        target.locations,
        target.products,
        target.stockLevels,
        target.movements,
        target.priceChanges,
        target.stockTakes,
        target.stockTakeItems,
        target.photos,
        // Settings are merged inside the same transaction (device identity kept).
        target.settings,
        // The undo journal belongs to the outgoing dataset: its rows point at
        // products and movements replace is about to delete, so it goes too
        // (a stale `product-updated` row could otherwise rewrite prices later).
        target.imports,
        target.importEntries,
      ],
      async () => {
        await Promise.all([
          target.brands.clear(),
          target.categories.clear(),
          target.locations.clear(),
          target.products.clear(),
          target.stockLevels.clear(),
          target.movements.clear(),
          target.priceChanges.clear(),
          target.stockTakes.clear(),
          target.stockTakeItems.clear(),
          target.photos.clear(),
          target.imports.clear(),
          target.importEntries.clear(),
        ]);
        await target.brands.bulkPut(t.brands);
        await target.categories.bulkPut(t.categories);
        await target.locations.bulkPut(t.locations);
        await target.products.bulkPut(t.products);
        barcodeConflicts = await resolveBarcodeConflicts(target);
        await target.stockLevels.bulkPut(t.stockLevels);
        await target.movements.bulkPut(t.movements);
        await target.priceChanges.bulkPut(t.priceChanges);
        await target.stockTakes.bulkPut(t.stockTakes);
        await target.stockTakeItems.bulkPut(t.stockTakeItems);
        // Settings keep the current device identity; everything else comes from
        // the file. Written in the same transaction as the data they describe.
        const current = await getSettings(target);
        const merged = new Map(t.settings.map((row) => [row.key, row.value]));
        merged.set('deviceName', current.deviceName);
        merged.set('devicePrefix', current.devicePrefix);
        // Settings absent from the file must not survive from the old dataset
        // (a stale PIN hash, for example). Defaults fill the required keys.
        await target.settings.clear();
        await target.settings.bulkPut(
          Array.from(merged.entries()).map(([key, value]) => ({ key, value })),
        );
        await ensureDefaults(target);
        // Photos ride in the same transaction too: a crash never leaves data
        // from the new file with photos from the old one.
        for (const [productId, kinds] of photos) {
          if (!kinds.thumb || !kinds.full) continue;
          await target.photos.put({
            productId,
            thumb: kinds.thumb,
            full: kinds.full,
            updatedAt: data.exportedAt,
          });
        }
        await rebuildStockLevels(target);
      },
    );
  } else {
    await target.transaction(
      'rw',
      [
        target.brands,
        target.categories,
        target.locations,
        target.products,
        target.stockLevels,
        target.movements,
        target.priceChanges,
        target.stockTakes,
        target.stockTakeItems,
        target.photos,
        // Renumbering a conflicting code reads and writes settings.nextProductNo.
        target.settings,
      ],
      async () => {
        await mergeTable(target.brands, t.brands);
        await mergeTable(target.categories, t.categories);
        await mergeTable(target.locations, t.locations);
        const merged = await mergeProductsRenumbering(target, t.products);
        renumbered = merged.renumbered;
        barcodeConflicts = merged.barcodeConflicts;
        // A merge keeps this device's settings but must never let its product
        // counter lag behind codes that arrived in the file.
        const incomingNext = t.settings.find((row) => row.key === 'nextProductNo')?.value;
        if (typeof incomingNext === 'number' && Number.isFinite(incomingNext)) {
          const current = await getSettings(target);
          if (incomingNext > current.nextProductNo) {
            await setSettings({ nextProductNo: Math.round(incomingNext) }, target);
          }
        }
        await mergeTable(target.movements, t.movements);
        await mergeTable(target.priceChanges, t.priceChanges);
        await mergeTable(target.stockTakes, t.stockTakes);
        await mergeTable(target.stockTakeItems, t.stockTakeItems);
        // Quantities are a cache recomputed from movements below, but a shelf
        // position is not derivable: the file's bin fills a level that has none,
        // and when both sides have one the newer row wins.
        for (const level of t.stockLevels) {
          if (!level.bin) continue;
          const existing = await target.stockLevels.get([level.productId, level.locationId]);
          if (existing?.bin && existing.updatedAt >= level.updatedAt) continue;
          await target.stockLevels.put({
            productId: level.productId,
            locationId: level.locationId,
            qty: existing?.qty ?? 0,
            bin: level.bin,
            updatedAt: Math.max(existing?.updatedAt ?? 0, level.updatedAt),
          });
        }
        for (const [productId, kinds] of photos) {
          if (!kinds.thumb || !kinds.full) continue;
          const existing = await target.photos.get(productId);
          if (existing && existing.updatedAt > data.exportedAt) continue;
          await target.photos.put({
            productId,
            thumb: kinds.thumb,
            full: kinds.full,
            updatedAt: data.exportedAt,
          });
        }
        await rebuildStockLevels(target);
      },
    );
  }

  return {
    mode,
    products: t.products.length,
    movements: t.movements.length,
    renumbered,
    barcodeConflicts,
  };
}
