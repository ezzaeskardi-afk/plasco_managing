import { webcrypto } from 'node:crypto';
import { beforeAll, describe, expect, it, vi } from 'vitest';
import { decryptBackup, isEncryptedBackup } from './backupCrypto';

/**
 * Generated on the Android build with `BackupCrypto.encrypt` and the password
 * `cross-1234`. The web must read the phone's bytes and the phone must read the
 * web's (the reverse fixture lives in the Android `BackupCryptoTest`); otherwise
 * a "password-protected backup" would only open on the device that wrote it.
 */
const ANDROID_FIXTURE =
  'UExTQ0VOQzHOx5nNdUQ/OFn65ySaImyJAAJJ8AAQAAAAAAAAAAAAILhEO8af9j0XgxMbHoPeKaZ2Hj5vFlgUIZ0Nuxf5uo2dT8RVAX2kbgiJibNsu4QHdg==';
const PLAIN = 'plasco-cross-platform-2026-12-16';

beforeAll(() => {
  if (!globalThis.crypto?.subtle) vi.stubGlobal('crypto', webcrypto);
});

function fixtureBlob(): Blob {
  const bytes = Uint8Array.from(atob(ANDROID_FIXTURE), (char) => char.charCodeAt(0));
  return new Blob([bytes as unknown as BlobPart]);
}

function bytesOf(blob: Blob): Promise<Uint8Array> {
  // jsdom's Blob has no arrayBuffer(); the app's own fallback does the same.
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(new Uint8Array(reader.result as ArrayBuffer));
    reader.onerror = () => reject(reader.error);
    reader.readAsArrayBuffer(blob);
  });
}

describe('password envelope interoperability', () => {
  it('decrypts an envelope written by the Android app', async () => {
    const blob = fixtureBlob();
    expect(await isEncryptedBackup(blob)).toBe(true);
    const plain = await decryptBackup(blob, 'cross-1234');
    expect(new TextDecoder().decode(await bytesOf(plain))).toBe(PLAIN);
  });

  it('rejects the Android fixture with the wrong password', async () => {
    await expect(decryptBackup(fixtureBlob(), 'cross-1235')).rejects.toMatchObject({
      code: 'password-wrong',
    });
  });
});
