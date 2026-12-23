import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { RouterProvider, createMemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AppProviders } from '@/app/providers';
import { db, ensureDefaults } from '@/db/dexie';
import { createProduct, getProduct, listLocations } from '@/db/repos';
import { wipeAll } from '@/db/seed';
import { fa } from '@/i18n/fa';
import { StockOpPage } from './StockOpPage';

// jsdom has no scrollIntoView or ResizeObserver; Radix Select/Switch need both.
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

function renderStockOp(op: string, productId?: string) {
  const search = productId ? `?product=${productId}` : '';
  const router = createMemoryRouter(
    [
      { path: '/products', element: <div>{fa.products.title}</div> },
      { path: '/products/:id', element: <div>product-detail</div> },
      { path: '/stock/:op', element: <StockOpPage /> },
    ],
    { initialEntries: ['/products', `/stock/${op}${search}`], initialIndex: 1 },
  );
  return render(
    <AppProviders>
      <RouterProvider router={router} />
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
  vi.restoreAllMocks();
});

describe('StockOpPage unsaved-change guard', () => {
  it('asks before leaving with a typed note and keeps editing on cancel', async () => {
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    renderStockOp('receive');
    const note = await screen.findByLabelText(fa.stock.reason);
    fireEvent.change(note, { target: { value: 'یادداشت آزمایشی' } });

    // Closing the tab must warn while there is an unsaved draft.
    const beforeUnload = new Event('beforeunload', { cancelable: true });
    window.dispatchEvent(beforeUnload);
    expect(beforeUnload.defaultPrevented).toBe(true);

    fireEvent.click(screen.getByRole('button', { name: fa.actions.cancel }));
    await waitFor(() => {
      expect(confirm).toHaveBeenCalledWith(
        `${fa.products.discardTitle}\n\n${fa.products.discardBody}`,
      );
    });
    // Cancelled confirm: still on the stock operation page, note intact.
    expect((screen.getByLabelText(fa.stock.reason) as HTMLTextAreaElement).value).toBe('یادداشت آزمایشی');

    confirm.mockReturnValue(true);
    fireEvent.click(screen.getByRole('button', { name: fa.actions.cancel }));
    await screen.findByText(fa.products.title);
  });

  it('marks an adjust target as unsaved and warns before unload', async () => {
    const product = await createProduct({ name: 'کالای آزمایشی', buyPrice: 1000, retailPrice: 1500 });
    renderStockOp('adjust', product.id);
    const target = await screen.findByLabelText(fa.stock.adjustTarget);
    fireEvent.change(target, { target: { value: '12' } });

    const beforeUnload = new Event('beforeunload', { cancelable: true });
    window.dispatchEvent(beforeUnload);
    expect(beforeUnload.defaultPrevented).toBe(true);
  });

  it('marks a transfer destination change as unsaved', async () => {
    const product = await createProduct({ name: 'کالای انتقالی', buyPrice: 1000, retailPrice: 1500 });
    renderStockOp('transfer', product.id);
    const toLocation = await screen.findByLabelText(fa.stock.toLocation);
    fireEvent.keyDown(toLocation, { key: 'ArrowDown' });
    const option = await screen.findByRole('option', { name: 'زیرزمین' });
    fireEvent.keyDown(option, { key: 'Enter' });

    await waitFor(() => {
      expect(toLocation.textContent).toContain('زیرزمین');
    });
    const beforeUnload = new Event('beforeunload', { cancelable: true });
    window.dispatchEvent(beforeUnload);
    expect(beforeUnload.defaultPrevented).toBe(true);
  });

  it('clears the guard on a successful receive submit', async () => {
    const product = await createProduct({ name: 'کالای ورودی', buyPrice: 1000, retailPrice: 1500 });
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    renderStockOp('receive', product.id);
    await screen.findByText(product.code);
    const locations = await listLocations();
    expect(locations.length).toBeGreaterThan(0);

    fireEvent.change(screen.getByLabelText(fa.stock.pieces, { selector: 'input' }), {
      target: { value: '5' },
    });
    fireEvent.click(screen.getByRole('button', { name: fa.stock.receive }));

    await screen.findByText('product-detail');
    expect(confirm).not.toHaveBeenCalled();
  });

  it('does not save a cleared per-carton field onto the product', async () => {
    const product = await createProduct({ name: 'کالای بدون کارتن', buyPrice: 1000, retailPrice: 1500 });
    renderStockOp('receive', product.id);
    await screen.findByText(product.code);

    const perCarton = screen.getByLabelText(fa.stock.perCarton);
    fireEvent.change(perCarton, { target: { value: '12' } });
    fireEvent.change(perCarton, { target: { value: '' } });
    fireEvent.change(screen.getByLabelText(fa.stock.pieces, { selector: 'input' }), {
      target: { value: '5' },
    });
    fireEvent.click(screen.getByRole('button', { name: fa.stock.receive }));

    await screen.findByText('product-detail');
    expect((await getProduct(product.id))?.packSize).toBe(1);
  });
});
