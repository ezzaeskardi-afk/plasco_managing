import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AlreadyUndoneError } from '@/db/movements';
import type { Movement } from '@/db/types';
import { fa } from '@/i18n/fa';
import { toastError, toastSuccess } from '@/lib/toast';
import { MovementRow } from './MovementRow';

const { undoMovement } = vi.hoisted(() => ({ undoMovement: vi.fn() }));

vi.mock('@/db/movements', () => ({
  AlreadyUndoneError: class AlreadyUndoneError extends Error {
    movementId: string;
    constructor(movementId: string) {
      super('AlreadyUndone');
      this.movementId = movementId;
    }
  },
  InsufficientStockError: class InsufficientStockError extends Error {
    available: number;
    constructor(available: number) {
      super('InsufficientStock');
      this.available = available;
    }
  },
  undoMovement,
}));
vi.mock('@/lib/toast', () => ({ toastError: vi.fn(), toastSuccess: vi.fn() }));
vi.mock('@/features/importexport/undoImport', () => ({ suggestImportUndoRemainder: vi.fn() }));

const movement: Movement = {
  id: 'm-1',
  productId: 'p-1',
  locationId: 'loc-shop',
  type: 'receive',
  qty: 5,
  at: 1_700_000_000_000,
  createdAt: 1_700_000_000_000,
  updatedAt: 1_700_000_000_000,
};

const undoButton = () => screen.queryByRole('button', { name: fa.actions.undo });
const undoneMark = () => screen.queryByText(new RegExp(fa.movements.undoneBy));

beforeEach(() => {
  undoMovement.mockReset();
  vi.mocked(toastError).mockReset();
  vi.mocked(toastSuccess).mockReset();
});

afterEach(() => {
  cleanup();
});

describe('MovementRow', () => {
  it('hides the undo button and shows the mark when the movement is already undone', () => {
    render(<MovementRow movement={movement} productName="کالای نمونه" alreadyUndone />);
    expect(undoneMark()).not.toBeNull();
    expect(undoButton()).toBeNull();
  });

  it('hides its own undo button and shows the mark after a successful undo', async () => {
    undoMovement.mockResolvedValue({ ...movement, id: 'm-undo', undoOf: movement.id, qty: -5 });
    render(<MovementRow movement={movement} productName="کالای نمونه" />);
    expect(undoButton()).not.toBeNull();

    fireEvent.click(undoButton()!);

    await waitFor(() => expect(toastSuccess).toHaveBeenCalledWith(fa.stock.undone));
    expect(undoMovement).toHaveBeenCalledWith(movement.id);
    expect(undoButton()).toBeNull();
    expect(undoneMark()).not.toBeNull();
  });

  it('says the movement was already undone instead of a generic failure', async () => {
    undoMovement.mockRejectedValue(new AlreadyUndoneError(movement.id));
    render(<MovementRow movement={movement} productName="کالای نمونه" />);

    fireEvent.click(undoButton()!);

    await waitFor(() =>
      expect(toastError).toHaveBeenCalledWith(fa.movements.alreadyUndone),
    );
    expect(toastError).not.toHaveBeenCalledWith(fa.stock.undoFailed);
    expect(undoButton()).toBeNull();
    expect(undoneMark()).not.toBeNull();
  });
});
