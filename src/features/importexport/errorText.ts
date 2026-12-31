import { isStorageFullError } from '@/app/persistStorage';
import { fa } from '@/i18n/fa';

/**
 * Detail line for a failed file/backup step. A full device or browser quota gets
 * the Persian storage sentence instead of the raw DOMException, while any other
 * failure keeps its own message so the toast can still say what went wrong.
 */
export function storageOrErrorMessage(error: unknown): string | undefined {
  if (isStorageFullError(error)) return fa.importexport.storageFull;
  return error instanceof Error ? error.message : undefined;
}
