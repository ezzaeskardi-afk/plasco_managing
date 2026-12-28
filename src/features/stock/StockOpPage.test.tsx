import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { RouterProvider, createMemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AppProviders } from '@/app/providers';
import { db, ensureDefaults } from '@/db/dexie';
import { applyMovement, productLevels } from '@/db/movements';
import { createProduct, getProduct, listLocations, listStockLevels } from '@/db/repos';
import { wipeAll } from '@/db/seed';
import { fa } from '@/i18n/fa';
import { StockOpPage } from './StockOpPage';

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

const createTestProduct = (name: string, packSize = 1) =>
  createProduct({ name, buyPrice: 1000, retailPrice: 1500, packSize });

function pickOption(trigger: HTMLElement, optionName: string) {
  fireEvent.keyDown(trigger, { key: 'ArrowDown' });
  return screen.findByRole('option', { name: optionName }).then((option) => {
    fireEvent.keyDown(option, { key: 'Enter' });
  });
}

function beforeUnloadWarns() {
  const event = new Event('beforeunload', { cancelable: true });
  window.dispatchEvent(event);
  return event.defaultPrevented;
}

const shopSwitch = () => screen.getByRole('switch', { name: fa.products.shopHasCartons });
const stepperButtons = () => screen.getAllByRole('button', { name: fa.stock.pieces });

beforeEach(async () => {
  localStorage.clear();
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
    expect(beforeUnloadWarns()).toBe(true);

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
    const product = await createTestProduct('کالای آزمایشی');
    renderStockOp('adjust', product.id);
    const target = await screen.findByLabelText(fa.stock.adjustTarget);
    expect(beforeUnloadWarns()).toBe(false);
    fireEvent.change(target, { target: { value: '12' } });
    expect(beforeUnloadWarns()).toBe(true);
  });

  it('marks a transfer destination change as unsaved', async () => {
    const product = await createTestProduct('کالای انتقالی');
    renderStockOp('transfer', product.id);
    await screen.findByLabelText(fa.stock.shopShelf);
    const toLocation = screen.getByLabelText(fa.stock.toLocation);
    expect(beforeUnloadWarns()).toBe(false);
    await pickOption(toLocation, 'زیرزمین');
    await waitFor(() => {
      expect(toLocation.textContent).toContain('زیرزمین');
    });
    expect(beforeUnloadWarns()).toBe(true);
  });

  it('ignores hidden fields so only active entry dirty the form', async () => {
    const product = await createTestProduct('کالای تمیز', 12);
    renderStockOp('receive', product.id);
    await screen.findByLabelText(fa.stock.shopShelf);
    expect(beforeUnloadWarns()).toBe(false);

    // Turning the shop switch on without typing keeps the form clean.
    fireEvent.click(shopSwitch());
    expect(beforeUnloadWarns()).toBe(false);

    // A different per-carton size dirties; returning to the product's own is clean.
    const perCarton = await screen.findByLabelText(fa.stock.perCarton);
    fireEvent.change(perCarton, { target: { value: '24' } });
    expect(beforeUnloadWarns()).toBe(true);
    fireEvent.change(perCarton, { target: { value: '12' } });
    expect(beforeUnloadWarns()).toBe(false);

    const cartons = screen.getByLabelText(fa.stock.cartons);
    fireEvent.change(cartons, { target: { value: '2' } });
    expect(beforeUnloadWarns()).toBe(true);
    fireEvent.change(cartons, { target: { value: '' } });
    expect(beforeUnloadWarns()).toBe(false);

    // Cartons typed while the shop switch is on stop counting once it is off.
    fireEvent.change(cartons, { target: { value: '2' } });
    expect(beforeUnloadWarns()).toBe(true);
    fireEvent.click(shopSwitch());
    expect(beforeUnloadWarns()).toBe(false);
  });

  it('clears the guard on a successful receive submit', async () => {
    const product = await createTestProduct('کالای ورودی');
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    renderStockOp('receive', product.id);
    await screen.findByText(product.code);

    fireEvent.change(screen.getByLabelText(fa.stock.shopShelf), { target: { value: '5' } });
    fireEvent.click(screen.getByRole('button', { name: fa.stock.receive }));

    await screen.findByText('product-detail');
    expect(confirm).not.toHaveBeenCalled();
  });
});

describe('StockOpPage location-aware quantity entry', () => {
  it('labels the shop shelf pieces, reveals cartons behind the switch and follows the shelf', async () => {
    const product = await createTestProduct('کالای مکانی', 12);
    renderStockOp('receive', product.id);

    const shelf = await screen.findByLabelText(fa.stock.shopShelf);
    expect(shopSwitch().getAttribute('aria-checked')).toBe('false');
    expect(screen.queryByLabelText(fa.stock.perCarton)).toBeNull();
    expect(screen.queryByLabelText(fa.stock.cartons)).toBeNull();
    expect(screen.queryByLabelText(fa.stock.pieces, { selector: 'input' })).toBeNull();

    fireEvent.change(shelf, { target: { value: '3' } });
    expect(screen.getByText('۳')).toBeTruthy();

    // Shop switch on: per-carton starts from the product's pack size, total = 12 × 2 + 3.
    fireEvent.click(shopSwitch());
    const perCarton = (await screen.findByLabelText(fa.stock.perCarton)) as HTMLInputElement;
    expect(perCarton.value).toBe('12');
    const cartons = screen.getByLabelText(fa.stock.cartons);
    fireEvent.change(cartons, { target: { value: '2' } });
    expect(screen.getByText('۲۷')).toBeTruthy();

    // Off hides the carton fields and drops cartons from the total; on restores both.
    fireEvent.click(shopSwitch());
    expect(screen.queryByLabelText(fa.stock.perCarton)).toBeNull();
    expect(screen.queryByLabelText(fa.stock.cartons)).toBeNull();
    expect(screen.getByText('۳')).toBeTruthy();
    fireEvent.click(shopSwitch());
    expect((screen.getByLabelText(fa.stock.perCarton) as HTMLInputElement).value).toBe('12');
    expect(screen.getByText('۲۷')).toBeTruthy();

    // Warehouse: per-carton + cartons only, no shop switch and no pieces field.
    const location = screen.getByLabelText(fa.stock.location);
    await pickOption(location, 'انبار');
    const warehouseCartons = (await screen.findByLabelText(fa.stock.warehouseCartons)) as HTMLInputElement;
    expect(warehouseCartons.value).toBe('2');
    expect(screen.queryByRole('switch', { name: fa.products.shopHasCartons })).toBeNull();
    expect(screen.queryByLabelText(fa.stock.shopShelf)).toBeNull();
    expect(screen.queryByLabelText(fa.stock.pieces, { selector: 'input' })).toBeNull();
    expect(screen.getByText('۲۴')).toBeTruthy();

    // Any other place: only «تعداد در {location}» counting pieces, keeping its own count.
    await pickOption(location, 'زیرزمین');
    const basementField = (await screen.findByLabelText(
      fa.stock.atLocation.replace('{location}', 'زیرزمین'),
    )) as HTMLInputElement;
    expect(basementField.value).toBe('3');
    expect(screen.queryByRole('switch', { name: fa.products.shopHasCartons })).toBeNull();
    expect(screen.queryByLabelText(fa.stock.perCarton)).toBeNull();
    expect(screen.getByText('۳')).toBeTruthy();
  });

  it('blocks cartons without a valid per-carton size, then saves the new packSize', async () => {
    const product = await createTestProduct('کالای کارتنی');
    renderStockOp('receive', product.id);
    const shelf = await screen.findByLabelText(fa.stock.shopShelf);
    fireEvent.change(shelf, { target: { value: '3' } });
    fireEvent.click(shopSwitch());

    // A product without cartons starts with a blank per-carton field.
    const perCarton = (await screen.findByLabelText(fa.stock.perCarton)) as HTMLInputElement;
    expect(perCarton.value).toBe('');
    fireEvent.change(screen.getByLabelText(fa.stock.cartons), { target: { value: '2' } });
    await screen.findByText(fa.stock.perCartonNeeded);

    // Cartons without per-carton must not be silently dropped as shelf-only pieces.
    fireEvent.click(screen.getByRole('button', { name: fa.stock.receive }));
    await waitFor(async () => {
      expect(await listStockLevels()).toHaveLength(0);
    });
    expect(screen.queryByText('product-detail')).toBeNull();

    fireEvent.change(perCarton, { target: { value: '12' } });
    expect(screen.queryByText(fa.stock.perCartonNeeded, { selector: 'p' })).toBeNull();
    expect(screen.getByText('۲۷')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: fa.stock.receive }));
    await screen.findByText('product-detail');

    const shop = (await listLocations()).find((l) => l.id === 'loc-shop');
    const levels = await listStockLevels();
    expect(levels.find((l) => l.locationId === shop?.id)?.qty).toBe(27);
    const saved = await getProduct(product.id);
    expect(saved?.packSize).toBe(12);
    expect(saved?.packLabel).toBe(fa.units.carton);
  });

  it('counts warehouse cartons × per-carton, steps cartons and saves packSize', async () => {
    const product = await createTestProduct('کالای انباری');
    renderStockOp('receive', product.id);
    await screen.findByLabelText(fa.stock.shopShelf);
    await pickOption(screen.getByLabelText(fa.stock.location), 'انبار');
    const cartons = (await screen.findByLabelText(fa.stock.warehouseCartons)) as HTMLInputElement;

    // Per-carton is missing: hint is shown and the steppers wait for a valid size.
    await screen.findByText(fa.stock.perCartonNeeded);
    expect(stepperButtons().every((b) => (b as HTMLButtonElement).disabled)).toBe(true);
    fireEvent.change(cartons, { target: { value: '2' } });
    fireEvent.click(screen.getByRole('button', { name: fa.stock.receive }));
    await waitFor(async () => {
      expect(await listStockLevels()).toHaveLength(0);
    });

    fireEvent.change(screen.getByLabelText(fa.stock.perCarton), { target: { value: '6' } });
    expect(screen.queryByText(fa.stock.perCartonNeeded, { selector: 'p' })).toBeNull();
    expect(screen.getByText('۱۲')).toBeTruthy();
    // The warehouse steppers step the carton count itself: +1 → 3 × 6 = 18.
    const steppers = stepperButtons();
    expect(steppers.every((b) => !(b as HTMLButtonElement).disabled)).toBe(true);
    fireEvent.click(steppers[2]!);
    expect(cartons.value).toBe('3');
    expect(screen.getByText('۱۸')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: fa.stock.receive }));
    await screen.findByText('product-detail');

    const warehouse = (await listLocations()).find((l) => l.id === 'loc-warehouse');
    const levels = await listStockLevels();
    expect(levels.find((l) => l.locationId === warehouse?.id)?.qty).toBe(18);
    expect((await getProduct(product.id))?.packSize).toBe(6);
  });

  it('counts pieces only at other places and steps them directly', async () => {
    const product = await createTestProduct('کالای زیرزمینی', 12);
    renderStockOp('receive', product.id);
    await screen.findByLabelText(fa.stock.shopShelf);
    await pickOption(screen.getByLabelText(fa.stock.location), 'زیرزمین');

    const field = (await screen.findByLabelText(
      fa.stock.atLocation.replace('{location}', 'زیرزمین'),
    )) as HTMLInputElement;
    expect(screen.queryByLabelText(fa.stock.perCarton)).toBeNull();
    fireEvent.change(field, { target: { value: '7' } });
    expect(screen.getByText('۷')).toBeTruthy();
    fireEvent.click(stepperButtons()[2]!);
    expect(field.value).toBe('8');
    fireEvent.click(screen.getByRole('button', { name: fa.stock.receive }));
    await screen.findByText('product-detail');

    const basement = (await listLocations()).find((l) => l.name === 'زیرزمین');
    const levels = await listStockLevels();
    expect(levels.find((l) => l.locationId === basement?.id)?.qty).toBe(8);
    expect((await getProduct(product.id))?.packSize).toBe(12);
  });

  it('never saves hidden carton values', async () => {
    const product = await createTestProduct('کالای مخفی');
    renderStockOp('receive', product.id);
    await screen.findByLabelText(fa.stock.shopShelf);
    const location = screen.getByLabelText(fa.stock.location);
    await pickOption(location, 'انبار');
    fireEvent.change(await screen.findByLabelText(fa.stock.perCarton), { target: { value: '24' } });
    fireEvent.change(screen.getByLabelText(fa.stock.warehouseCartons), { target: { value: '2' } });
    expect(screen.getByText('۴۸')).toBeTruthy();

    // Back to the shop with the switch still off: cartons and per-carton are hidden.
    await pickOption(location, 'مغازه');
    const shelf = (await screen.findByLabelText(fa.stock.shopShelf)) as HTMLInputElement;
    expect(shelf.value).toBe('');
    fireEvent.change(shelf, { target: { value: '5' } });
    expect(screen.getByText('۵')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: fa.stock.receive }));
    await screen.findByText('product-detail');
    expect((await getProduct(product.id))?.packSize).toBe(1);

  });

  it('does not save a cleared per-carton field onto the product', async () => {
    const product = await createTestProduct('کالای بدون کارتن');
    renderStockOp('receive', product.id);
    await screen.findByLabelText(fa.stock.shopShelf);
    fireEvent.click(shopSwitch());
    const perCarton = await screen.findByLabelText(fa.stock.perCarton);
    fireEvent.change(perCarton, { target: { value: '12' } });
    fireEvent.change(perCarton, { target: { value: '' } });
    fireEvent.change(screen.getByLabelText(fa.stock.shopShelf), { target: { value: '4' } });
    fireEvent.click(screen.getByRole('button', { name: fa.stock.receive }));
    await screen.findByText('product-detail');
    expect((await getProduct(product.id))?.packSize).toBe(1);
  });

  it('resets quantities and adopts the new product packSize when the product changes', async () => {
    await createTestProduct('کالای الف', 12);
    await createTestProduct('کالای ب', 6);
    renderStockOp('receive');
    await screen.findByLabelText(fa.stock.location);
    await pickOption(screen.getByLabelText(fa.stock.location), 'انبار');

    fireEvent.change(await screen.findByPlaceholderText(fa.stock.pickProduct), {
      target: { value: 'کالای الف' },
    });
    fireEvent.click(await screen.findByRole('button', { name: /کالای الف/ }));
    const firstPerCarton = (await screen.findByLabelText(fa.stock.perCarton)) as HTMLInputElement;
    expect(firstPerCarton.value).toBe('12');
    fireEvent.change(screen.getByLabelText(fa.stock.warehouseCartons), { target: { value: '2' } });
    expect(screen.getByText('۲۴')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: fa.actions.clear }));
    fireEvent.change(await screen.findByPlaceholderText(fa.stock.pickProduct), {
      target: { value: 'کالای ب' },
    });
    fireEvent.click(await screen.findByRole('button', { name: /کالای ب/ }));
    const nextPerCarton = (await screen.findByLabelText(fa.stock.perCarton)) as HTMLInputElement;
    await waitFor(() => {
      expect(nextPerCarton.value).toBe('6');
    });
    expect((screen.getByLabelText(fa.stock.warehouseCartons) as HTMLInputElement).value).toBe('');
    expect(screen.getByText(fa.common.pieces).parentElement?.textContent).toContain('۰');
  });

  it('takes its quantity from the source shelf in a transfer', async () => {
    const product = await createTestProduct('کالای انتقالی', 12);
    const locations = await listLocations();
    const shop = locations.find((l) => l.id === 'loc-shop')!;
    await applyMovement({
      productId: product.id,
      locationId: shop.id,
      type: 'initial',
      qty: 20,
    });
    renderStockOp('transfer', product.id);
    const shelf = await screen.findByLabelText(fa.stock.shopShelf);
    const toLocation = screen.getByLabelText(fa.stock.toLocation);

    fireEvent.click(shopSwitch());
    fireEvent.change(shelf, { target: { value: '2' } });
    fireEvent.change(await screen.findByLabelText(fa.stock.cartons), { target: { value: '1' } });
    expect(screen.getByText('۱۴')).toBeTruthy();
    await pickOption(toLocation, 'زیرزمین');
    fireEvent.click(screen.getByRole('button', { name: fa.stock.transfer }));
    await screen.findByText('product-detail');

    const basement = locations.find((l) => l.name === 'زیرزمین')!;
    const levels = await productLevels(product.id);
    expect(levels.find((l) => l.locationId === shop.id)?.qty).toBe(6);
    expect(levels.find((l) => l.locationId === basement.id)?.qty).toBe(14);
  });
});
