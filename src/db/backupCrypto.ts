/**
 * Optional password protection for backup archives.
 *
 * Layout (all integers big-endian):
 *   magic       8 bytes  "PLSCENC1"
 *   salt       16 bytes  random, PBKDF2-HMAC-SHA256
 *   iterations  4 bytes  PBKDF2 rounds (150,000)
 *   chunkSize   4 bytes  plaintext bytes per AES-GCM chunk (1 MiB)
 *   plainLen    8 bytes  exact plaintext (ZIP) length
 *   then ceil(plainLen / chunkSize) AES-256-GCM chunks, each followed by its
 *   16-byte tag. Nonce = salt[0..4) || chunk index (uint64). AAD = the 40-byte
 *   header || chunk index (uint64), so header edits, reordering, duplication
 *   or truncation all fail authentication.
 *
 * Android (BackupCrypto.kt) reads/writes the same bytes with PBKDF2WithHmacSHA256
 * and AES/GCM/NoPadding.
 */
export const ENCRYPTED_MAGIC = 'PLSCENC1';
export const ENCRYPTED_ITERATIONS = 150_000;
export const ENCRYPTED_CHUNK_SIZE = 1024 * 1024;
export const ENCRYPTED_HEADER_BYTES = 40;
const MAGIC_BYTES = new TextEncoder().encode(ENCRYPTED_MAGIC);
const SALT_BYTES = 16;
const TAG_BYTES = 16;

export class BackupCryptoError extends Error {
  constructor(readonly code: string) {
    super(code);
    this.name = 'BackupCryptoError';
  }
}

function subtleOrThrow(): SubtleCrypto {
  const subtle = globalThis.crypto?.subtle as SubtleCrypto | undefined;
  if (!subtle) throw new BackupCryptoError('crypto-unavailable');
  return subtle;
}

async function readBytes(blob: Blob): Promise<Uint8Array> {
  // jsdom (the test environment) and older WebKit do not implement
  // Blob.arrayBuffer(); FileReader is the portable fallback.
  if (typeof blob.arrayBuffer === 'function') return new Uint8Array(await blob.arrayBuffer());
  return new Promise<Uint8Array>((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(new Uint8Array(reader.result as ArrayBuffer));
    reader.onerror = () => reject(new BackupCryptoError('read-failed'));
    reader.readAsArrayBuffer(blob);
  });
}

function startsWithMagic(bytes: Uint8Array): boolean {
  if (bytes.length < MAGIC_BYTES.length) return false;
  for (let i = 0; i < MAGIC_BYTES.length; i += 1) {
    if (bytes[i] !== MAGIC_BYTES[i]) return false;
  }
  return true;
}

/** Sniffs only the first 8 bytes; ordinary ZIP files start with "PK". */
export async function isEncryptedBackup(blob: Blob): Promise<boolean> {
  if (blob.size < ENCRYPTED_HEADER_BYTES) return false;
  return startsWithMagic(await readBytes(blob.slice(0, MAGIC_BYTES.length)));
}

function writeUint32(view: DataView, offset: number, value: number): void {
  view.setUint32(offset, value, false);
}

function writeUint64(view: DataView, offset: number, value: number): void {
  view.setBigUint64(offset, BigInt(value), false);
}

function nonceFor(salt: Uint8Array, index: number): Uint8Array {
  const nonce = new Uint8Array(12);
  nonce.set(salt.subarray(0, 4), 0);
  new DataView(nonce.buffer).setBigUint64(4, BigInt(index), false);
  return nonce;
}

function aadFor(header: Uint8Array, index: number): Uint8Array {
  const aad = new Uint8Array(header.length + 8);
  aad.set(header, 0);
  new DataView(aad.buffer).setBigUint64(header.length, BigInt(index), false);
  return aad;
}

async function deriveKey(
  password: string,
  salt: Uint8Array,
  iterations: number,
  usage: 'encrypt' | 'decrypt',
): Promise<CryptoKey> {
  const subtle = subtleOrThrow();
  const base = await subtle.importKey('raw', new TextEncoder().encode(password), 'PBKDF2', false, [
    'deriveKey',
  ]);
  return subtle.deriveKey(
    { name: 'PBKDF2', salt: salt as unknown as BufferSource, iterations, hash: 'SHA-256' },
    base,
    { name: 'AES-GCM', length: 256 },
    false,
    [usage],
  );
}

/** Encrypts a ZIP blob into the PLSCENC1 envelope chunk by chunk. */
export async function encryptBackup(blob: Blob, password: string): Promise<Blob> {
  if (!password) throw new BackupCryptoError('password-required');
  const subtle = subtleOrThrow();
  const salt = new Uint8Array(SALT_BYTES);
  globalThis.crypto.getRandomValues(salt);

  const header = new Uint8Array(ENCRYPTED_HEADER_BYTES);
  header.set(MAGIC_BYTES, 0);
  header.set(salt, 8);
  const view = new DataView(header.buffer);
  writeUint32(view, 24, ENCRYPTED_ITERATIONS);
  writeUint32(view, 28, ENCRYPTED_CHUNK_SIZE);
  writeUint64(view, 32, blob.size);

  const key = await deriveKey(password, salt, ENCRYPTED_ITERATIONS, 'encrypt');
  const parts: BlobPart[] = [header];
  let index = 0;
  for (let offset = 0; offset < blob.size; offset += ENCRYPTED_CHUNK_SIZE) {
    const plain = await readBytes(blob.slice(offset, offset + ENCRYPTED_CHUNK_SIZE));
    const cipher = await subtle.encrypt(
      {
        name: 'AES-GCM',
        iv: nonceFor(salt, index) as unknown as BufferSource,
        additionalData: aadFor(header, index) as unknown as BufferSource,
      },
      key,
      plain as unknown as BufferSource,
    );
    parts.push(new Uint8Array(cipher));
    index += 1;
  }
  return new Blob(parts, { type: 'application/octet-stream' });
}

/** Authenticates and decrypts a PLSCENC1 envelope back into the ZIP bytes. */
export async function decryptBackup(blob: Blob, password: string): Promise<Blob> {
  if (!password) throw new BackupCryptoError('password-required');
  if (blob.size < ENCRYPTED_HEADER_BYTES) throw new BackupCryptoError('encrypted-truncated');
  const header = await readBytes(blob.slice(0, ENCRYPTED_HEADER_BYTES));
  if (!startsWithMagic(header)) throw new BackupCryptoError('not-encrypted');
  const view = new DataView(header.buffer, header.byteOffset, header.byteLength);
  const iterations = view.getUint32(24, false);
  const chunkSize = view.getUint32(28, false);
  const plainLen = Number(view.getBigUint64(32, false));
  if (
    iterations < 10_000 ||
    iterations > 2_000_000 ||
    chunkSize < 4096 ||
    chunkSize > 16 * 1024 * 1024 ||
    !Number.isSafeInteger(plainLen) ||
    plainLen < 0
  ) {
    throw new BackupCryptoError('encrypted-header-invalid');
  }
  const chunks = plainLen === 0 ? 0 : Math.ceil(plainLen / chunkSize);
  const expectedSize = ENCRYPTED_HEADER_BYTES + plainLen + chunks * TAG_BYTES;
  if (blob.size !== expectedSize) throw new BackupCryptoError('encrypted-truncated');

  const salt = header.subarray(8, 8 + SALT_BYTES);
  const subtle = subtleOrThrow();
  const key = await deriveKey(password, salt, iterations, 'decrypt');
  const parts: BlobPart[] = [];
  for (let index = 0; index < chunks; index += 1) {
    const plainStart = index * chunkSize;
    const plainSize = Math.min(chunkSize, plainLen - plainStart);
    const start = ENCRYPTED_HEADER_BYTES + plainStart + index * TAG_BYTES;
    const cipher = await readBytes(blob.slice(start, start + plainSize + TAG_BYTES));
    let plain: ArrayBuffer;
    try {
      plain = await subtle.decrypt(
        {
          name: 'AES-GCM',
          iv: nonceFor(salt, index) as unknown as BufferSource,
          additionalData: aadFor(header, index) as unknown as BufferSource,
        },
        key,
        cipher as unknown as BufferSource,
      );
    } catch {
      // GCM cannot tell a wrong password from a tampered file; both are fatal.
      throw new BackupCryptoError('password-wrong');
    }
    if (plain.byteLength !== plainSize) throw new BackupCryptoError('password-wrong');
    parts.push(new Uint8Array(plain));
  }
  return new Blob(parts, { type: 'application/zip' });
}
