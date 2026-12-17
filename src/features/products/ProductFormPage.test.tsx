import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { RouterProvider, createMemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { AppProviders } from '@/app/providers';
import { db, ensureDefaults } from '@/db/dexie';
import { listCategories } from '@/db/repos';
import { wipeAll } from '@/db/seed';
import { fa } from '@/i18n/fa';
import { ProductFormPage } from './ProductFormPage';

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

function renderNewProduct() {
  const router = createMemoryRouter([{ path: '/products/new', element: <ProductFormPage /> }], {
    initialEntries: ['/products/new'],
  });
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

afterEach(cleanup);

describe('ProductFormPage', () => {
  it('offers shop cartons behind a switch and labels the opening count by the chosen shelf', async () => {
    renderNewProduct();
    // Default shelf is the shop: location first, then shelf pieces; cartons are opt-in.
    const shopField = await screen.findByLabelText(fa.products.openingShelf);
    const location = screen.getByLabelText(fa.products.openingLocation);
    const shopSwitch = screen.getByRole('switch', { name: fa.products.shopHasCartons });
    expect(shopSwitch.getAttribute('aria-checked')).toBe('false');
    expect(screen.queryByLabelText(fa.products.packSize)).toBeNull();
    expect(screen.queryByLabelText(fa.stock.cartons)).toBeNull();
    expect(screen.queryByLabelText(fa.stock.pieces)).toBeNull();
    expect(
      location.compareDocumentPosition(shopField) & Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();

    // The old packaging unit and minimum-stock fields are gone from the form.
    expect(screen.queryByLabelText('واحد بسته')).toBeNull();
    expect(screen.queryByLabelText('کمترین موجودی')).toBeNull();
    expect(screen.queryByText('همهٔ موجودی‌ها با «عدد» ذخیره می‌شود.')).toBeNull();

    fireEvent.change(shopField, { target: { value: '3' } });
    expect(screen.getByText('۳')).toBeTruthy();

    // Turning the switch on reveals per-carton and cartons after the shelf field.
    fireEvent.click(shopSwitch);
    const packField = await screen.findByLabelText(fa.products.packSize);
    const cartonField = screen.getByLabelText(fa.stock.cartons);
    expect(
      shopField.compareDocumentPosition(packField) & Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();
    expect(
      packField.compareDocumentPosition(cartonField) & Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();
    fireEvent.change(packField, { target: { value: '12' } });
    fireEvent.change(cartonField, { target: { value: '2' } });
    expect(screen.getByText('۲۷')).toBeTruthy();

    // Turning it off hides both fields and drops cartons from the total.
    fireEvent.click(shopSwitch);
    expect(screen.queryByLabelText(fa.products.packSize)).toBeNull();
    expect(screen.queryByLabelText(fa.stock.cartons)).toBeNull();
    expect(screen.getByText('۳')).toBeTruthy();
    fireEvent.click(shopSwitch);
    expect(screen.getByText('۲۷')).toBeTruthy();

    // Warehouse keeps per-carton, hides the shop switch and counts cartons only.
    fireEvent.keyDown(location, { key: 'ArrowDown' });
    const warehouse = await screen.findByRole('option', { name: 'انبار' });
    fireEvent.keyDown(warehouse, { key: 'Enter' });
    const warehouseField = await screen.findByLabelText(fa.products.openingWarehouse);
    expect(screen.queryByRole('switch', { name: fa.products.shopHasCartons })).toBeNull();
    expect(screen.queryByLabelText(fa.stock.cartons)).toBeNull();
    expect((screen.getByLabelText(fa.products.packSize) as HTMLInputElement).value).toBe('12');
    expect((warehouseField as HTMLInputElement).value).toBe('2');
    expect(screen.getByText('۲۴')).toBeTruthy();

    // Any other shelf uses its own name, counts pieces only and keeps the shelf count.
    fireEvent.keyDown(location, { key: 'ArrowDown' });
    const basement = await screen.findByRole('option', { name: 'زیرزمین' });
    fireEvent.keyDown(basement, { key: 'Enter' });
    const basementField = await screen.findByLabelText('تعداد موجودی در زیرزمین');
    expect((basementField as HTMLInputElement).value).toBe('3');
    expect(screen.getByText('۳')).toBeTruthy();
  });

  it('creates a category inline and selects it when the shop has none yet', async () => {
    renderNewProduct();
    const input = await screen.findByLabelText(fa.products.newCategoryPlaceholder);
    const add = screen.getByRole('button', { name: fa.products.addCategory }) as HTMLButtonElement;
    expect(add.disabled).toBe(true);

    fireEvent.change(input, { target: { value: 'نوشیدنی' } });
    expect(add.disabled).toBe(false);
    fireEvent.click(add);

    await waitFor(async () => {
      expect((await listCategories()).map((category) => category.name)).toEqual(['نوشیدنی']);
    });
    await waitFor(() => {
      expect((input as HTMLInputElement).value).toBe('');
    });
    expect(add.disabled).toBe(true);
  });
});
