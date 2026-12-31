import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { AppProviders } from '@/app/providers';
import { db, ensureDefaults } from '@/db/dexie';
import { seedSynthetic, wipeAll } from '@/db/seed';
import { fa } from '@/i18n/fa';
import { DashboardPage } from './DashboardPage';

function renderDashboard() {
  return render(
    <AppProviders>
      <MemoryRouter>
        <DashboardPage />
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

describe('DashboardPage', () => {
  it('offers to add the first product when the catalogue is empty', async () => {
    renderDashboard();
    expect(await screen.findByText(fa.products.new)).toBeTruthy();
  });

  it('renders the KPI surface and breakdowns once products exist', async () => {
    await seedSynthetic({ count: 5, brands: 2 }, db);
    renderDashboard();

    expect(await screen.findByText(fa.dashboard.retailValue)).toBeTruthy();
    expect(await screen.findByText(fa.dashboard.costValue)).toBeTruthy();
    expect(await screen.findByText(fa.dashboard.potentialProfit)).toBeTruthy();
    expect(await screen.findByText(fa.dashboard.byLocation)).toBeTruthy();
  });

  it('marks the original row undone in recent movements so it cannot be undone twice', async () => {
    await seedSynthetic({ count: 2, brands: 1 }, db);
    renderDashboard();

    const undoButtons = await screen.findAllByRole('button', { name: fa.actions.undo });
    expect(undoButtons).toHaveLength(2);
    fireEvent.click(undoButtons[0]!);

    // A new undo row lands on top (marked because it has undoOf), and the
    // original row is marked too, so only the untouched movement keeps a button.
    await waitFor(() => {
      expect(screen.getAllByRole('button', { name: fa.actions.undo })).toHaveLength(1);
      // The local undoneHere flag hides the first button before the live query
      // returns the compensating row; wait for both marks so this cannot race.
      expect(screen.getAllByText(new RegExp(fa.movements.undoneBy))).toHaveLength(2);
    });
  });
});
