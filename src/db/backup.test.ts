import { webcrypto } from 'node:crypto';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { strToU8, zipSync } from 'fflate';
import { SCHEMA_VERSION } from '@/app/version';
import { createBackup, readBackup, restoreBackup, BackupInvalidError } from './backup';
import { isEncryptedBackup } from './backupCrypto';
import { PlascoDb } from './dexie';
import { applyMovement } from './movements';
import { rebuildStockLevels } from './rebuild';
import { createProduct, listProducts, setSettings, updateProduct } from './repos';

let db: PlascoDb;
let dbIndex = 0;

beforeAll(() => {
  // jsdom exposes getRandomValues but not subtle; the backup envelope needs
  // the real WebCrypto implementation Node provides.
  if (!globalThis.crypto?.subtle) vi.stubGlobal('crypto', webcrypto);
});

beforeEach(async () => {
  dbIndex += 1;
  db = new PlascoDb(`test-backup-${dbIndex}`);
  await db.open();
});

afterEach(async () => {
  await db.delete();
});

async function seedCatalogue(target: PlascoDb) {
  const product = await createProduct(
    { name: 'ظرف غذا', buyPrice: 10_000, retailPrice: 15_000, packSize: 12, barcodes: ['111'] },
    target,
  );
  await applyMovement({ productId: product.id, locationId: 'loc-shop', type: 'receive', qty: 20 }, target);
  await applyMovement({ productId: product.id, locationId: 'loc-shop', type: 'sale', qty: -5 }, target);
  await updateProduct(product.id, { retailPrice: 18_000 }, {}, target);
  return product;
}

/**
 * jsdom + fake-indexeddb cannot persist a Blob (it comes back as `{}`), so the
 * photo bytes are only exercised in the browser. The row itself is written here
 * to prove that an unreadable photo yields a readable error instead of a crash.
 */
async function seedUnreadablePhoto(productId: string, target: PlascoDb) {
  await target.photos.put({
    productId,
    thumb: {} as Blob,
    full: {} as Blob,
    updatedAt: Date.now(),
  });
}

function zipData(data: unknown): Blob {
  return new Blob([zipSync({ 'data.json': strToU8(JSON.stringify(data)) }) as unknown as BlobPart]);
}

function emptyTables() {
  return {
    brands: [],
    categories: [],
    locations: [],
    products: [],
    stockLevels: [],
    movements: [],
    priceChanges: [],
    stockTakes: [],
    stockTakeItems: [],
    settings: [],
  };
}

describe('backup and restore', () => {
  it('round-trips every table through replace mode', async () => {
    const product = await seedCatalogue(db);
    const { blob, summary } = await createBackup(db);
    expect(blob.size).toBeGreaterThan(0);
    expect(summary.products).toBe(1);
    expect(summary.movements).toBe(2);
    // The caller marks the backup only after the file has actually been saved.
    expect(await db.settings.get('lastBackupAt')).toBeUndefined();

    const { data } = await readBackup(blob);
    // The stamp follows the schema generation, not a frozen number.
    expect(data.schemaVersion).toBe(SCHEMA_VERSION);
    expect(data.tables.products).toHaveLength(1);

    // Wipe, then restore.
    await db.products.clear();
    await db.movements.clear();
    await db.stockLevels.clear();
    await db.photos.clear();
    await db.priceChanges.clear();

    const result = await restoreBackup(blob, 'replace', db);
    expect(result.products).toBe(1);
    expect(result.movements).toBe(2);

    const restored = await db.products.get(product.id);
    expect(restored?.retailPrice).toBe(18_000);
    expect((await db.stockLevels.get([product.id, 'loc-shop']))?.qty).toBe(15);
    expect(await db.priceChanges.count()).toBe(1);
  });

  it('optionally password-protects a backup and refuses a wrong/missing password', async () => {
    await seedCatalogue(db);
    const { blob } = await createBackup(db, { password: 'shop secret' });

    expect(await isEncryptedBackup(blob)).toBe(true);
    await expect(readBackup(blob)).rejects.toMatchObject({ detail: 'password-required' });
    await expect(readBackup(blob, { password: 'wrong' })).rejects.toMatchObject({
      detail: 'password-wrong',
    });

    const { data } = await readBackup(blob, { password: 'shop secret' });
    expect(data.tables.products).toHaveLength(1);
    expect(data.tables.movements).toHaveLength(2);
  });

  it('refuses a data.json that expands beyond the size cap', async () => {
    const oversized = new Uint8Array(65 * 1024 * 1024);
    const blob = new Blob([zipSync({ 'data.json': oversized }) as unknown as BlobPart], {
      type: 'application/zip',
    });
    await expect(readBackup(blob)).rejects.toMatchObject({ detail: 'data-json-too-large' });
  });

  it('fails with a readable error when a stored photo cannot be read', async () => {
    const product = await seedCatalogue(db);
    await seedUnreadablePhoto(product.id, db);
    await expect(createBackup(db)).rejects.toBeInstanceOf(BackupInvalidError);
  });

  it('keeps levels equal to the movement ledger after a restore', async () => {
    const product = await seedCatalogue(db);
    const { blob } = await createBackup(db);
    await db.stockLevels.clear();
    await restoreBackup(blob, 'replace', db);

    const movements = await db.movements.where('productId').equals(product.id).toArray();
    const sum = movements.reduce((total, movement) => total + movement.qty, 0);
    expect((await db.stockLevels.get([product.id, 'loc-shop']))?.qty).toBe(sum);
    expect(sum).toBe(15);
  });

  it('merge keeps the newer row and does not duplicate ids', async () => {
    const product = await seedCatalogue(db);
    const { blob } = await createBackup(db);

    // The live row becomes newer than the backup file.
    await updateProduct(product.id, { retailPrice: 25_000 }, {}, db);

    await restoreBackup(blob, 'merge', db);

    expect(await db.products.count()).toBe(1);
    expect((await db.products.get(product.id))?.retailPrice).toBe(25_000);
    expect(await db.movements.count()).toBe(2);
    expect((await listProducts(db)).length).toBe(1);
    expect((await listProducts(db))[0]?.code).toBe(product.code);
  });

  it('merge raises nextProductNo from the file without a code clash', async () => {
    await seedCatalogue(db);

    const other = new PlascoDb(`test-backup-other-${dbIndex}`);
    await other.open();
    try {
      await createProduct(
        { name: 'سطل', code: 'OTHER-1', buyPrice: 5_000, retailPrice: 9_000 },
        other,
      );
      await setSettings({ nextProductNo: 50 }, other);
      const moved = await createBackup(other);

      const result = await restoreBackup(moved.blob, 'merge', db);
      expect(result.renumbered).toBe(0);
      expect((await db.settings.get('nextProductNo'))?.value).toBe(50);
    } finally {
      await other.delete();
    }
  });

  it('accepts a merge of a second device catalogue without losing rows', async () => {
    await seedCatalogue(db);

    const other = new PlascoDb(`test-backup-other-${dbIndex}`);
    await other.open();
    try {
      await createProduct({ name: 'سطل', buyPrice: 5_000, retailPrice: 9_000 }, other);
      const moved = await createBackup(other);
      const result = await restoreBackup(moved.blob, 'merge', db);
      expect(await db.products.count()).toBe(2);
      // Both devices start at P-00001, so the incoming code had to be renumbered.
      expect(result.renumbered).toBe(1);
      const codes = (await listProducts(db)).map((row) => row.code).sort();
      expect(new Set(codes).size).toBe(2);
    } finally {
      await other.delete();
    }
  });

  it('skips taken codes when renumbering instead of colliding', async () => {
    await seedCatalogue(db);
    // A second local product, and a stale counter: a fresh renumber would
    // generate P-00001/P-00002 and hit the unique index twice.
    await createProduct({ name: 'سبد', buyPrice: 6_000, retailPrice: 9_500 }, db);
    await setSettings({ nextProductNo: 1 }, db);

    const other = new PlascoDb(`test-backup-other-${dbIndex}`);
    await other.open();
    try {
      await createProduct({ name: 'سطل', buyPrice: 5_000, retailPrice: 9_000 }, other);
      const moved = await createBackup(other);
      const result = await restoreBackup(moved.blob, 'merge', db);
      expect(result.renumbered).toBe(1);
      expect(await db.products.count()).toBe(3);
      const codes = (await listProducts(db)).map((row) => row.code).sort();
      expect(new Set(codes).size).toBe(3);
      expect(codes).toContain('P-00003');
    } finally {
      await other.delete();
    }
  });

  it('uses a stable tie-break when both devices wrote the same timestamp', async () => {
    const seeded = await seedCatalogue(db);
    const local = await db.products.get(seeded.id);
    if (!local) throw new Error('expected the seeded product');
    const at = 5;
    await db.products.put({
      ...local,
      name: 'AAA',
      nameN: 'AAA',
      barcodes: [],
      updatedAt: at,
    });
    const incoming = {
      ...local,
      name: 'ZZZ',
      nameN: 'ZZZ',
      barcodes: [],
      updatedAt: at,
    };
    const data = {
      schemaVersion: SCHEMA_VERSION,
      exportedAt: Date.now(),
      tables: { ...emptyTables(), products: [incoming] },
    };

    await restoreBackup(zipData(data), 'merge', db);

    // Both devices see the same canonical winner, not whichever file ran last.
    expect((await db.products.get(seeded.id))?.name).toBe('ZZZ');
  });

  it('deduplicates a barcode conflict by the smallest product id', async () => {
    const at = 1_000;
    const first = {
      id: 'aaa',
      code: 'P-00001',
      name: 'اول',
      nameN: 'اول',
      barcodes: ['6260000000012'],
      packLabel: 'کارتن',
      packSize: 1,
      buyPrice: 1_000,
      retailPrice: 2_000,
      active: true,
      createdAt: at,
      updatedAt: at,
    };
    await db.products.put(first);
    const incoming = {
      ...first,
      id: 'bbb',
      code: 'P-00002',
      name: 'دوم',
      nameN: 'دوم',
      updatedAt: at + 10,
    };
    const data = {
      schemaVersion: SCHEMA_VERSION,
      exportedAt: Date.now(),
      tables: { ...emptyTables(), products: [incoming] },
    };

    const result = await restoreBackup(zipData(data), 'merge', db);

    expect(result.barcodeConflicts).toBe(1);
    expect((await db.products.get('aaa'))?.barcodes).toEqual(['6260000000012']);
    // The loser keeps its row but loses the duplicate claim; bumping its
    // timestamp carries that decision back to the other device.
    expect((await db.products.get('bbb'))?.barcodes).toEqual([]);
    expect((await db.products.get('bbb'))?.updatedAt).toBe(at + 11);
  });

  it('snapshots claimant timestamps before bumping losers, matching Android', async () => {
    const row = (id: string, barcodes: string[], updatedAt: number) => ({
      id,
      code: `P-${id}`,
      name: id,
      nameN: id,
      barcodes,
      packLabel: 'کارتن',
      packSize: 1,
      buyPrice: 1,
      retailPrice: 2,
      active: true,
      createdAt: 1,
      updatedAt,
    });
    await db.products.bulkPut([
      row('aaa', ['X'], 1_000),
      row('bbb', ['X', 'Y'], 1),
      row('ccc', ['Y'], 2),
    ]);
    await restoreBackup(
      zipData({ schemaVersion: SCHEMA_VERSION, exportedAt: Date.now(), tables: emptyTables() }),
      'merge',
      db,
    );

    // b loses X to a (1000), then c loses Y to b using b's ORIGINAL stamp (1),
    // so c is bumped above 2, not above b's new 1001. Android runs the same rule.
    expect((await db.products.get('aaa'))?.updatedAt).toBe(1_000);
    expect((await db.products.get('bbb'))?.updatedAt).toBe(1_001);
    expect((await db.products.get('ccc'))?.updatedAt).toBe(3);
    expect((await db.products.get('bbb'))?.barcodes).toEqual(['Y']);
    expect((await db.products.get('ccc'))?.barcodes).toEqual([]);
  });

  it('does not let a skipped incoming row reserve a code', async () => {
    const a = await createProduct({ name: 'الف', buyPrice: 1_000, retailPrice: 2_000 }, db);
    const b = await createProduct({ name: 'ب', buyPrice: 1_000, retailPrice: 2_000 }, db);
    const aRow = await db.products.get(a.id);
    if (!aRow) throw new Error('expected the seeded product');

    // A stale copy of A whose code now belongs to B; it must be skipped, and
    // the fresh row C must keep its own free P-00003.
    const staleA = { ...aRow, code: b.code, updatedAt: 1 };
    const incomingC = {
      ...aRow,
      id: 'incoming-c',
      code: 'P-00003',
      name: 'سطل تازه',
      nameN: 'سطل تازه',
      createdAt: Date.now(),
      updatedAt: Date.now(),
    };
    const data = {
      schemaVersion: SCHEMA_VERSION,
      exportedAt: Date.now(),
      tables: {
        brands: [],
        categories: [],
        locations: [],
        products: [staleA, incomingC],
        stockLevels: [],
        movements: [],
        priceChanges: [],
        stockTakes: [],
        stockTakeItems: [],
        settings: [],
      },
    };
    const blob = new Blob([
      zipSync({ 'data.json': strToU8(JSON.stringify(data)) }) as unknown as BlobPart,
    ]);

    const result = await restoreBackup(blob, 'merge', db);

    expect(result.renumbered).toBe(0);
    expect((await db.products.get('incoming-c'))?.code).toBe('P-00003');
    expect((await db.products.get(a.id))?.code).toBe('P-00001');
    expect((await db.products.get(b.id))?.code).toBe('P-00002');
    expect((await db.settings.get('nextProductNo'))?.value).toBe(3);
  });

  it('merge keeps the shelf label from the file on a bin-less level', async () => {
    const product = await seedCatalogue(db);
    await db.stockLevels.update([product.id, 'loc-shop'], { bin: 'قفسه ۳' });
    const { blob } = await createBackup(db);

    const other = new PlascoDb(`test-backup-other-${dbIndex}`);
    await other.open();
    try {
      const row = await db.products.get(product.id);
      if (!row) throw new Error('expected the seeded product');
      await other.products.put({ ...row });
      await applyMovement(
        { productId: product.id, locationId: 'loc-shop', type: 'receive', qty: 7 },
        other,
      );

      await restoreBackup(blob, 'merge', other);
      const level = await other.stockLevels.get([product.id, 'loc-shop']);
      // The ledger wins for the count (20 − 5 + 7); the file's label travels.
      expect(level?.qty).toBe(22);
      expect(level?.bin).toBe('قفسه ۳');
    } finally {
      await other.delete();
    }
  });

  it('drops the import journal when replace swaps the dataset but merge keeps it', async () => {
    const product = await seedCatalogue(db);
    await db.imports.add({
      id: 'batch-1',
      fileName: 'لیست.xlsx',
      created: 1,
      updated: 1,
      movements: 0,
      createdAt: 1,
      updatedAt: 1,
    });
    await db.importEntries.add({
      id: 'entry-1',
      batchId: 'batch-1',
      kind: 'product-created',
      productId: product.id,
    });

    const { blob } = await createBackup(db);

    // Merge is additive: the device's own undo journal must survive.
    await restoreBackup(blob, 'merge', db);
    expect(await db.imports.count()).toBe(1);
    expect(await db.importEntries.count()).toBe(1);

    // Replace deletes the outgoing dataset, so its undo journal goes with it —
    // a surviving product-updated entry could otherwise rewrite prices later.
    await restoreBackup(blob, 'replace', db);
    expect(await db.imports.count()).toBe(0);
    expect(await db.importEntries.count()).toBe(0);
  });

  it('replace drops settings that the file does not contain', async () => {
    const product = await seedCatalogue(db);
    await setSettings({ deviceName: 'این گوشی', devicePrefix: 'A' }, db);
    const { blob } = await createBackup(db);

    await setSettings({ costLockPinHash: 'stale-hash' }, db);
    await restoreBackup(blob, 'replace', db);

    expect(await db.settings.get('costLockPinHash')).toBeUndefined();
    expect((await db.settings.get('deviceName'))?.value).toBe('این گوشی');
    expect((await db.settings.get('devicePrefix'))?.value).toBe('A');
    expect((await db.products.get(product.id))?.name).toBe(product.name);
  });

  it('refuses a backup that a newer app version wrote', async () => {
    const newer = {
      schemaVersion: SCHEMA_VERSION + 1,
      exportedAt: Date.now(),
      tables: {
        brands: [],
        categories: [],
        locations: [],
        products: [],
        stockLevels: [],
        movements: [],
        priceChanges: [],
        stockTakes: [],
        stockTakeItems: [],
        settings: [],
      },
    };
    const blob = new Blob([
      zipSync({ 'data.json': strToU8(JSON.stringify(newer)) }) as unknown as BlobPart,
    ]);

    const failure = await readBackup(blob).catch((error: unknown) => error);
    expect(failure).toBeInstanceOf(BackupInvalidError);
    expect((failure as BackupInvalidError).detail).toContain(String(SCHEMA_VERSION + 1));

    // The refusal must come before anything is wiped: the shop data stays.
    await seedCatalogue(db);
    await expect(restoreBackup(blob, 'replace', db)).rejects.toBeInstanceOf(BackupInvalidError);
    expect(await db.products.count()).toBe(1);
    expect(await db.movements.count()).toBe(2);
  });

  it('rejects a file that is not a backup and leaves data untouched', async () => {
    await seedCatalogue(db);
    const junk = new Blob([new Uint8Array([1, 2, 3, 4])]);

    await expect(restoreBackup(junk, 'replace', db)).rejects.toBeInstanceOf(BackupInvalidError);
    expect(await db.products.count()).toBe(1);
    expect(await db.movements.count()).toBe(2);
  });

  it('rebuilds the cache when a restored file carries stale levels', async () => {
    const product = await seedCatalogue(db);
    await db.stockLevels.update([product.id, 'loc-shop'], { qty: 999 });

    await rebuildStockLevels(db);
    expect((await db.stockLevels.get([product.id, 'loc-shop']))?.qty).toBe(15);
  });
});
