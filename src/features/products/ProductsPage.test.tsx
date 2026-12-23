import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { RouterProvider, createMemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AppProviders } from '@/app/providers';
import { db, ensureDefaults } from '@/db/dexie';
import { createProduct } from '@/db/repos';
import { wipeAll } from '@/db/seed';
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

function renderProducts() {
  const router = createMemoryRouter(
    [
      { path: '/products', element: <ProductsPage /> },
      { path: '/products/:id/edit', element: <div>edit-page</div> },
      { path: '/products/:id', element: <div>detail-page</div> },
    ],
    { initialEntries: ['/products'] },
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
  await createProduct({ name: 'ظرف غذا', buyPrice: 10_000, retailPrice: 15_000 });
});

afterEach(cleanup);

describe('ProductsPage', () => {
  it('offers a direct edit button on each product row', async () => {
    renderProducts();
    const edit = await screen.findByRole('button', {
      name: `${fa.actions.edit} — ظرف غذا`,
    });
    fireEvent.click(edit);
    await waitFor(() => expect(screen.getByText('edit-page')).toBeTruthy());
  });
});
