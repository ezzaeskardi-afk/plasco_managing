import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { RouterProvider, createMemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { AppProviders } from '@/app/providers';
import { db, ensureDefaults } from '@/db/dexie';
import { listCategories, listProducts, listStockLevels } from '@/db/repos';
import { wipeAll } from '@/db/seed';
import { fa } from '@/i18n/fa';
import { ProductFormPage } from './ProductFormPage';

// jsdom has no scrollIntoView, ResizeObserver or pointer capture; Radix Select/Switch need them.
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
if (!globalThis.PointerEvent) {
  class PointerEventPolyfill extends MouseEvent {
    pointerType: string;
    pointerId: number;
    constructor(type: string, params: PointerEventInit = {}) {
      super(type, params);
      this.pointerType = params.pointerType ?? '';
      this.pointerId = params.pointerId ?? 0;
    }
  }
  globalThis.PointerEvent = PointerEventPolyfill as unknown as typeof PointerEvent;
}

function renderProductForm(initialEntries: string[] = ['/products/new']) {
  const router = createMemoryRouter(
    [
      { path: '/products/new', element: <ProductFormPage /> },
      { path: '/products/:id/edit', element: <ProductFormPage /> },
      { path: '/products', element: <div>products-list</div> },
      { path: '/products/:id', element: <div>product-detail</div> },
    ],
    { initialEntries },
  );
  return render(
    <AppProviders>
      <RouterProvider router={router} />
    </AppProviders>,
  );
}

const renderNewProduct = () => renderProductForm();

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
    // No phantom carton size: blank means the product has no carton.
    expect((packField as HTMLInputElement).value).toBe('');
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

    // The category control opens a dropdown on click and picks the clicked option.
    const trigger = screen.getByLabelText(fa.products.filterCategory);
    fireEvent.pointerDown(trigger, { button: 0, ctrlKey: false, pointerType: 'mouse' });
    const option = await screen.findByRole('option', { name: 'نوشیدنی' });
    fireEvent.click(option);
    await waitFor(() => {
      expect(trigger.textContent).toContain('نوشیدنی');
    });
  });

  it('warns before leaving after a price is edited', async () => {
    renderNewProduct();
    const retail = await screen.findByLabelText(fa.products.retailPrice);
    fireEvent.change(retail, { target: { value: '1500' } });

    const beforeUnload = new Event('beforeunload', { cancelable: true });
    window.dispatchEvent(beforeUnload);
    expect(beforeUnload.defaultPrevented).toBe(true);
  });

  it('saves the entered shelf quantity and shows it in edit without a phantom carton size', async () => {
    renderNewProduct();
    const name = await screen.findByLabelText(fa.products.name);
    fireEvent.change(name, { target: { value: 'ظرف تست' } });
    // New price labels are on the form.
    expect(screen.getByLabelText(fa.products.buyPrice)).toBeTruthy();
    expect(screen.getByLabelText(fa.products.retailPrice)).toBeTruthy();
    expect(screen.getByLabelText(fa.products.wholesalePrice)).toBeTruthy();

    // Shop default, cartons off: the shelf count is pieces, not cartons.
    const shelf = await screen.findByLabelText(fa.products.openingShelf);
    fireEvent.change(shelf, { target: { value: '5' } });
    fireEvent.click(screen.getByRole('button', { name: fa.actions.save }));
    await waitFor(() => expect(screen.getByText('products-list')).toBeTruthy());

    const products = await listProducts();
    const product = products.find((item) => item.name === 'ظرف تست');
    expect(product?.packSize).toBe(1);
    const levels = await listStockLevels();
    expect(levels.find((level) => level.productId === product?.id)?.qty).toBe(5);

    cleanup();
    renderProductForm([`/products/${product?.id}/edit`]);
    // Edit shows where the 5 pieces actually sit and does not invent a carton size of 1.
    const shopRow = (await screen.findByText('مغازه')).closest('li');
    expect(shopRow?.textContent).toContain('۵');
    const packField = screen.getByLabelText(fa.products.packSize) as HTMLInputElement;
    expect(packField.value).toBe('');
  });
});
