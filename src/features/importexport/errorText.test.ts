import { describe, expect, it } from 'vitest';
import { fa } from '@/i18n/fa';
import { storageOrErrorMessage } from './errorText';

describe('storageOrErrorMessage', () => {
  it('turns any quota failure into the Persian storage message', () => {
    expect(storageOrErrorMessage(new DOMException('quota', 'QuotaExceededError'))).toBe(
      fa.importexport.storageFull,
    );
    expect(storageOrErrorMessage({ name: 'UnknownError', code: 22 })).toBe(fa.importexport.storageFull);
    expect(
      storageOrErrorMessage({ name: 'AbortError', inner: { name: 'QuotaExceededError' } }),
    ).toBe(fa.importexport.storageFull);
  });

  it('keeps other error messages and ignores non-errors', () => {
    expect(storageOrErrorMessage(new Error('boom'))).toBe('boom');
    expect(storageOrErrorMessage('boom')).toBeUndefined();
    expect(storageOrErrorMessage(null)).toBeUndefined();
  });
});
