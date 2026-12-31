import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { PlascoDb } from '@/db/dexie';
import { fa } from '@/i18n/fa';
import { toastError } from '@/lib/toast';
import { confirmAndUndoImport } from './undoImport';

vi.mock('@/lib/toast', () => ({
  toastAction: vi.fn(),
  toastError: vi.fn(),
  toastSuccess: vi.fn(),
}));

let db: PlascoDb;
let dbIndex = 0;

beforeEach(async () => {
  dbIndex += 1;
  db = new PlascoDb(`test-undo-error-${dbIndex}`);
  await db.open();
  vi.clearAllMocks();
});

afterEach(async () => {
  vi.restoreAllMocks();
  await db.delete();
});

describe('import undo error text', () => {
  it('shows the Persian storage message when the browser quota is full', async () => {
    vi.spyOn(db.imports, 'get').mockRejectedValue(new DOMException('quota', 'QuotaExceededError'));

    await expect(confirmAndUndoImport('batch-1', db)).resolves.toBe(false);
    expect(toastError).toHaveBeenCalledWith(fa.errors.title, fa.importexport.storageFull);
  });

  it('keeps the real message for any other failure', async () => {
    vi.spyOn(db.imports, 'get').mockRejectedValue(new Error('boom'));

    await expect(confirmAndUndoImport('batch-1', db)).resolves.toBe(false);
    expect(toastError).toHaveBeenCalledWith(fa.errors.title, 'boom');
  });
});
