import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { RouterProvider, createMemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { AppProviders } from '@/app/providers';
import { db, ensureDefaults } from '@/db/dexie';
import { listCategories } from '@/db/repos';
import { wipeAll } from '@/db/seed';
import { fa } from '@/i18n/fa';
import { ProductFormPage } from './ProductFormPage';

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
  it('puts per-carton, cartons, loose pieces and the live total in one stock panel', async () => {
    renderNewProduct();
    expect(await screen.findByLabelText(fa.products.packSize)).toBeTruthy();
    expect(screen.getByLabelText(fa.stock.cartons)).toBeTruthy();
    expect(screen.getByLabelText(fa.stock.pieces)).toBeTruthy();
    expect(screen.getByLabelText(fa.products.openingLocation)).toBeTruthy();

    // The old packaging unit and minimum-stock fields are gone from the form.
    expect(screen.queryByLabelText('واحد بسته')).toBeNull();
    expect(screen.queryByLabelText('کمترین موجودی')).toBeNull();
    expect(screen.queryByText('همهٔ موجودی‌ها با «عدد» ذخیره می‌شود.')).toBeNull();

    fireEvent.change(screen.getByLabelText(fa.products.packSize), { target: { value: '12' } });
    fireEvent.change(screen.getByLabelText(fa.stock.cartons), { target: { value: '2' } });
    fireEvent.change(screen.getByLabelText(fa.stock.pieces), { target: { value: '3' } });
    expect(screen.getByText('۲۷')).toBeTruthy();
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
