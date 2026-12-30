import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { AppProviders } from '@/app/providers';
import { db, ensureDefaults } from '@/db/dexie';
import { applyMovement, applyTransfer, productLevels } from '@/db/movements';
import { createProduct } from '@/db/repos';
import { wipeAll } from '@/db/seed';
import { fa } from '@/i18n/fa';
import { MovementsPage } from './MovementsPage';

// jsdom has no scrollIntoView, ResizeObserver or pointer capture; Radix Select needs them.
if (!Element.prototype.scrollIntoView) {
  Element.prototype.scrollIntoView = () => {};
}
if (!globalThis.ResizeObserver) {
  globalThis.ResizeObserver = class {
    observe() {}
    unobserve() {}
    disconnect() {}
  } as unknown as typeof ResizeObserver;
}
if (!Element.prototype.hasPointerCapture) {
  Element.prototype.hasPointerCapture = () => false;
  Element.prototype.setPointerCapture = () => {};
  Element.prototype.releasePointerCapture = () => {};
}

const undoButtons = () => screen.queryAllByRole('button', { name: fa.actions.undo });

function renderPage() {
  return render(
    <AppProviders>
      <MemoryRouter>
        <MovementsPage />
      </MemoryRouter>
    </AppProviders>,
  );
}

beforeEach(async () => {
  await db.open();
  await wipeAll(db);
  await ensureDefaults(db);
});

afterEach(() => {
  cleanup();
});

describe('MovementsPage undo state', () => {
  it('keeps a transfer-out row marked undone even when its undo row is hidden by the type filter', async () => {
    const product = await createProduct({
      name: 'ظرف',
      buyPrice: 1000,
      retailPrice: 1500,
      packSize: 12,
    });
    await applyMovement({
      productId: product.id,
      locationId: 'loc-shop',
      type: 'initial',
      qty: 10,
    });
    await applyTransfer(product.id, 'loc-shop', 'loc-warehouse', 4);

    renderPage();
    expect(await screen.findAllByRole('button', { name: fa.actions.undo })).toHaveLength(3);

    fireEvent.click(screen.getByRole('button', { name: fa.movements.transfer_out }));
    await waitFor(() => expect(undoButtons()).toHaveLength(1));
    fireEvent.click(undoButtons()[0]!);
    await waitFor(() => expect(undoButtons()).toHaveLength(0));
    await waitFor(() =>
      expect(screen.getAllByText(new RegExp(fa.movements.undoneBy))).toHaveLength(2),
    );
    const levels = await productLevels(product.id, db);
    expect(levels.find((l) => l.locationId === 'loc-shop')?.qty).toBe(10);
    expect(levels.find((l) => l.locationId === 'loc-warehouse')?.qty).toBe(0);

    // Remount with the filter still on transfer_out: the row's own undo record is
    // a transfer_in row, so the filtered list cannot see it; the ledger lookup must.
    cleanup();
    renderPage();
    // With no filter, only the untouched initial movement keeps an undo button.
    await waitFor(() => expect(undoButtons()).toHaveLength(1));
    fireEvent.click(screen.getByRole('button', { name: fa.movements.transfer_out }));
    await waitFor(() =>
      expect(screen.getAllByText(new RegExp(fa.movements.undoneBy))).toHaveLength(2),
    );
    expect(undoButtons()).toHaveLength(0);
  });
});
