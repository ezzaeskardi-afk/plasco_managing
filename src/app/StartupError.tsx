import { useState } from 'react';
import { Button } from '@/components/ui/button';
import { resetDatabase } from '@/db/dexie';
import { fa } from '@/i18n/fa';

/**
 * Startup failure screen: the database could not be opened (private mode,
 * blocked storage, an older build opening a newer store, or the app opened
 * straight from the file system). Without this the page would stay blank.
 */
export function StartupError({ message, canReset }: { message: string; canReset: boolean }) {
  const [busy, setBusy] = useState(false);

  const reset = async () => {
    if (!window.confirm(fa.errors.resetConfirm)) return;
    setBusy(true);
    try {
      await resetDatabase();
      window.location.reload();
    } catch {
      window.alert(fa.errors.resetFailed);
      setBusy(false);
    }
  };

  return (
    <div className="flex min-h-[100dvh] flex-col items-center justify-center gap-4 p-6 text-center">
      <h1 className="text-heading font-bold text-ink">
        {canReset ? fa.errors.versionTitle : fa.errors.storageTitle}
      </h1>
      <p className="max-w-[30rem] text-crate">
        {canReset ? fa.errors.versionBody : fa.errors.storageBody}
      </p>
      <p dir="ltr" className="max-w-full overflow-x-auto text-[0.8rem] text-crate">
        {message}
      </p>
      <div className="flex flex-wrap justify-center gap-2">
        <Button onClick={() => window.location.reload()}>{fa.errors.reload}</Button>
        {canReset ? (
          <Button variant="secondary" disabled={busy} onClick={() => void reset()}>
            {fa.errors.resetAction}
          </Button>
        ) : null}
      </div>
    </div>
  );
}
