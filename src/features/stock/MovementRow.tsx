import { Undo2 } from 'lucide-react';
import { useState } from 'react';
import type { Movement } from '@/db/types';
import { formatJalali, formatQty, formatTime } from '@/domain/format';
import { fa } from '@/i18n/fa';
import { toastError, toastSuccess } from '@/lib/toast';
import { suggestImportUndoRemainder } from '@/features/importexport/undoImport';
import { AlreadyUndoneError, InsufficientStockError, undoMovement } from '@/db/movements';
import { MOVEMENT_LABELS, movementTone } from './labels';

export function MovementRow({
  movement,
  locationName,
  productName,
  showUndo = true,
  alreadyUndone = false,
  onUndone,
}: {
  movement: Movement;
  locationName?: string;
  productName?: string;
  showUndo?: boolean;
  /** A compensating undo row already exists for this movement (same rule as Android). */
  alreadyUndone?: boolean;
  onUndone?: () => void;
}) {
  const [busy, setBusy] = useState(false);
  // Set when this row itself was reversed from here, so the button disappears
  // at once even if the list still holds the pre-undo page.
  const [undoneHere, setUndoneHere] = useState(false);
  const undone = Boolean(movement.undoOf) || alreadyUndone || undoneHere;

  return (
    <li className="flex min-h-16 items-center gap-3 border-b border-line px-4 last:border-b-0">
      <div className="min-w-0 flex-1">
        <p className="truncate font-medium text-ink">
          {MOVEMENT_LABELS[movement.type]}
          {productName ? <span className="font-normal text-crate"> · {productName}</span> : null}
        </p>
        <p className="truncate text-[0.8rem] text-crate">
          {formatJalali(movement.at)} · {formatTime(movement.at)}
          {locationName ? ` · ${locationName}` : ''}
          {movement.note ? ` · ${movement.note}` : ''}
          {undone ? ` · ${fa.movements.undoneBy}` : ''}
        </p>
      </div>
      <span className={`tnum min-w-12 shrink-0 text-end font-extrabold ${movementTone(movement.qty)}`}>
        {movement.qty > 0 ? '+' : movement.qty < 0 ? '−' : ''}
        {formatQty(Math.abs(movement.qty))}
      </span>
      {showUndo && !undone ? (
        <button
          type="button"
          disabled={busy}
          aria-label={fa.actions.undo}
          onClick={async () => {
            if (busy) return;
            setBusy(true);
            try {
              await undoMovement(movement.id);
              setUndoneHere(true);
              toastSuccess(fa.stock.undone);
              onUndone?.();
              // Undoing a receive puts pieces back: a half-reverted import may
              // now be able to finish, and the offer is cheap when it cannot.
              void suggestImportUndoRemainder();
            } catch (error) {
              if (error instanceof InsufficientStockError) {
                // The undo would push this shelf below zero because the pieces
                // were sold since: name the reason instead of a generic error.
                toastError(
                  fa.stock.insufficient,
                  fa.stock.insufficientHint.replace('{available}', formatQty(error.available)),
                );
              } else if (error instanceof AlreadyUndoneError) {
                // Another tab or an earlier tap got there first. The movement
                // *is* undone; say so and stop offering the undo.
                setUndoneHere(true);
                toastError(fa.movements.alreadyUndone);
              } else {
                toastError(fa.errors.title);
              }
            } finally {
              setBusy(false);
            }
          }}
          className="flex size-10 items-center justify-center rounded-input text-crate hover:bg-frost active:bg-line/40 disabled:opacity-50"
        >
          <Undo2 className="size-5" />
        </button>
      ) : (
        <span className="w-10" />
      )}
    </li>
  );
}
