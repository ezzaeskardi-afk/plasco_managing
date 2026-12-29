import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { RouterProvider, createMemoryRouter, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AppProviders } from '@/app/providers';
import { db, ensureDefaults } from '@/db/dexie';
import { createBrand, createCategory, createProduct } from '@/db/repos';
import { wipeAll } from '@/db/seed';
import { formatQty } from '@/domain/format';
import { fa } from '@/i18n/fa';
import { ProductsPage } from './ProductsPage';

// jsdom gives the scroll element no height, so the real virtualizer would render no rows.
vi.mock('@tanstack/react-virtual', () => ({
  useVirtualizer: ({ count }: { count: number }) => ({
    getTotalSize: () => count * 68,
    getVirtualItems: () =>
      Array.from({ length: count }, (_, index) => ({
        key: index,
        index,
        start: index * 68,
        size: 68,
      })),
  }),
}));

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location-search">{location.search}</div>;
}

function renderProducts(initialEntries: string[] = ['/products']) {
  const router = createMemoryRouter(
    [
      {
        path: '/products',
        element: (
          <>
            <ProductsPage />
            <LocationProbe />
          </>
        ),
      },
      { path: '/products/:id/edit', element: <div>edit-page</div> },
      { path: '/products/:id', element: <div>detail-page</div> },
    ],
    { initialEntries },
  );
  return render(
    <AppProviders>
      <RouterProvider router={router} />
    </AppProviders>,
  );
}

async function seedCatalog() {
  const brand = await createBrand({ name: 'برند آفتاب' });
  const category = await createCategory({ name: 'دسته آشپزخانه' });
  await createProduct({
    name: 'پیت حلبی',
    variant: 'قرمز ۱۰ لیتری',
    family: 'گروه ظروف',
    brandId: brand.id,
    categoryId: category.id,
    code: 'P-00077',
    barcodes: ['6261234567890'],
    buyPrice: 1_000,
    retailPrice: 2_000,
  });
  await createProduct({
    name: 'نی پلاستیکی',
    variant: 'مشکی بلند',
    brandId: brand.id,
    barcodes: ['6269999999999'],
    buyPrice: 500,
    retailPrice: 900,
  });
}

function searchInput(): HTMLInputElement {
  return screen.getByRole('searchbox', { name: fa.actions.search }) as HTMLInputElement;
}

function typeSearch(value: string) {
  fireEvent.change(searchInput(), { target: { value } });
}

const countLabel = (count: string) => `${count} ${fa.products.countLabel}`;

beforeEach(async () => {
  await db.open();
  await wipeAll(db);
  await ensureDefaults(db);
  await createProduct({ name: 'ظرف غذا', buyPrice: 10_000, retailPrice: 15_000 });
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

describe('ProductsPage', () => {
  it('offers a direct edit button on each product row', async () => {
    renderProducts();
    const edit = await screen.findByRole('button', {
      name: `${fa.actions.edit} — ظرف غذا`,
    });
    fireEvent.click(edit);
    await waitFor(() => expect(screen.getByText('edit-page')).toBeTruthy());
  });

  it('shows a compact search pill, not a full-width box, with a shortcut hint', async () => {
    renderProducts();
    await screen.findByRole('searchbox', { name: fa.actions.search });
    const input = searchInput();
    // The pill is a small rounded field: a fixed width lives on the wrapper, not flex-1.
    expect(input.className).toContain('rounded-full');
    const pill = input.parentElement as HTMLElement;
    expect(pill.className).toContain('rounded-full');
    expect(pill.className).toMatch(/\bw-40\b/);
    expect(pill.className).toContain('focus-within:w-44');
    expect(pill.className).not.toContain('flex-1');
    // It also grows on wider screens and stays shrinkable on very narrow phones.
    expect(pill.className).toContain('sm:w-52');
    expect(pill.className).toContain('shrink');
    // Empty field shows the «/» hint and no clear button.
    expect(screen.queryByRole('button', { name: fa.actions.clear })).toBeNull();
    expect(pill.textContent).toContain('/');
  });

  it('finds products by brand, category, variant, family, code and barcode', async () => {
    await seedCatalog();
    renderProducts();
    await screen.findByText(countLabel('۳'));
    const all = ['پیت حلبی', 'نی پلاستیکی', 'ظرف غذا'];

    const searchFor = async (query: string, expected: string[]) => {
      typeSearch(query);
      await waitFor(() => {
        for (const name of expected) expect(screen.getByText(new RegExp(name))).toBeTruthy();
        expect(screen.getByText(countLabel(formatQty(expected.length)))).toBeTruthy();
      });
      for (const name of all) {
        if (!expected.includes(name)) expect(screen.queryByText(new RegExp(name))).toBeNull();
      }
    };

    await searchFor('آفتاب', ['پیت حلبی', 'نی پلاستیکی']);
    await searchFor('آشپزخانه', ['پیت حلبی']);
    await searchFor('قرمز', ['پیت حلبی']);
    await searchFor('گروه ظروف', ['پیت حلبی']);
    await searchFor('P-00077', ['پیت حلبی']);
    await searchFor('6269999', ['نی پلاستیکی']);
    await searchFor('ظرف غذا', ['ظرف غذا']);
    // Persian digits normalize the same as Latin ones; two words may match different fields.
    await searchFor('۶۲۶۱۲۳۴', ['پیت حلبی']);
    await searchFor('پیت آفتاب', ['پیت حلبی']);
  });

  it('clears the search with the clear button and keeps the full list', async () => {
    await seedCatalog();
    renderProducts();
    await screen.findByText(countLabel('۳'));

    typeSearch('آفتاب');
    await waitFor(() => expect(screen.getByText(countLabel('۲'))).toBeTruthy());
    const clear = await screen.findByRole('button', { name: fa.actions.clear });
    expect(searchInput().value).toBe('آفتاب');

    fireEvent.click(clear);
    await waitFor(() => expect(screen.getByText(countLabel('۳'))).toBeTruthy());
    expect(searchInput().value).toBe('');
    expect(screen.queryByRole('button', { name: fa.actions.clear })).toBeNull();
    expect(document.activeElement).toBe(searchInput());
  });

  it('writes the settled query to the URL once and adopts an external ?q=', async () => {
    await seedCatalog();
    renderProducts();
    await screen.findByText(countLabel('۳'));

    typeSearch('آفتاب');
    await waitFor(() => expect(screen.getByTestId('location-search').textContent).toContain('q='));
    expect(decodeURIComponent(screen.getByTestId('location-search').textContent ?? '')).toContain('q=آفتاب');
    await waitFor(() => expect(screen.getByText(countLabel('۲'))).toBeTruthy());

    cleanup();
    renderProducts([`/products?q=${encodeURIComponent('نی پلاستیکی')}`]);
    await waitFor(() => expect(searchInput().value).toBe('نی پلاستیکی'));
    await waitFor(() => expect(screen.getByText(countLabel('۱'))).toBeTruthy());
    expect(screen.getByText(/نی پلاستیکی/)).toBeTruthy();
    expect(screen.queryByText(/پیت حلبی/)).toBeNull();
  });

  it('focuses the search with «/» and clears it with Escape', async () => {
    renderProducts();
    await screen.findByRole('searchbox', { name: fa.actions.search });
    const input = searchInput();
    fireEvent.keyDown(window, { key: '/' });
    expect(document.activeElement).toBe(input);

    typeSearch('ظرف');
    expect(input.value).toBe('ظرف');
    fireEvent.keyDown(input, { key: 'Escape' });
    expect(input.value).toBe('');
    expect(document.activeElement).toBe(input);
    // A second Escape leaves the field.
    fireEvent.keyDown(input, { key: 'Escape' });
    expect(document.activeElement).not.toBe(input);
  });
});
