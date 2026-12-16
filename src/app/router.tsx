import { createHashRouter, Navigate, RouterProvider } from 'react-router-dom';
import { AppShell } from './AppShell';
import { DashboardPage } from '@/features/dashboard/DashboardPage';
import { ProductsPage } from '@/features/products/ProductsPage';
import { ProductFormPage } from '@/features/products/ProductFormPage';
import { ProductDetailPage } from '@/features/products/ProductDetailPage';
import { StockOpPage } from '@/features/stock/StockOpPage';
import { MovementsPage } from '@/features/stock/MovementsPage';
import {
  StockTakeCountPage,
  StockTakeListPage,
  StockTakeNewPage,
  StockTakeReviewPage,
} from '@/features/stocktake/StockTakePages';
import { DataPage } from '@/features/importexport/DataPage';
import { MorePage } from '@/features/settings/MorePage';
import { StatusPage } from '@/features/settings/StatusPage';
import { LabelsPage } from '@/features/settings/LabelsPage';
import { SettingsPage } from '@/features/settings/SettingsPage';

/**
 * A data router (not a plain <HashRouter>) because the unsaved-change guards on
 * the product form and stock-take use `useBlocker`, which only exists there.
 * The hash keeps the build usable from any sub-path, exactly as before.
 */
const router = createHashRouter([
  {
    element: <AppShell />,
    children: [
      { index: true, element: <DashboardPage /> },
      { path: 'products', element: <ProductsPage /> },
      { path: 'products/new', element: <ProductFormPage /> },
      { path: 'products/:id', element: <ProductDetailPage /> },
      { path: 'products/:id/edit', element: <ProductFormPage /> },
      { path: 'stock/:op', element: <StockOpPage /> },
      { path: 'movements', element: <MovementsPage /> },
      { path: 'stocktake', element: <StockTakeListPage /> },
      { path: 'stocktake/new', element: <StockTakeNewPage /> },
      { path: 'stocktake/:id', element: <StockTakeCountPage /> },
      { path: 'stocktake/:id/review', element: <StockTakeReviewPage /> },
      { path: 'more', element: <MorePage /> },
      { path: 'more/labels', element: <LabelsPage /> },
      { path: 'more/data', element: <DataPage /> },
      { path: 'more/settings', element: <SettingsPage /> },
      { path: 'more/status', element: <StatusPage /> },
      { path: '*', element: <Navigate to="/" replace /> },
    ],
  },
]);

export function AppRouter() {
  return <RouterProvider router={router} />;
}
