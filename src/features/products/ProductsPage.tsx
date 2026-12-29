import { useLiveQuery } from 'dexie-react-hooks';
import { Banknote, Filter, PackageOpen, Pencil, Plus, Search, SearchX, X } from 'lucide-react';
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { StockStack } from '@/components/common/StockStack';
import { Button } from '@/components/ui/button';
import { EmptyState, Select } from '@/components/ui/misc';
import { Sheet, SheetContent } from '@/components/ui/sheet';
import { listBrands, listCategories, listLocations, listProducts, listStockLevels } from '@/db/repos';
import type { Product } from '@/db/types';
import { displayProductName, formatQty } from '@/domain/format';
import { buildSearchIndex, searchIndex } from '@/domain/search';
import { productTotals, stockState } from '@/domain/valuation';
import { fa } from '@/i18n/fa';
import { cn } from '@/lib/utils';
import { useSettings } from '@/app/settings-context';
import { useVirtualizer } from '@tanstack/react-virtual';
import { PriceEditSheet } from './PriceEditSheet';
import { ProductThumb } from './ProductThumb';

type SortKey = 'name' | 'qty' | 'value';

export function ProductsPage() {
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const { costVisible } = useSettings();
  const urlQuery = params.get('q') ?? '';
  const [term, setTerm] = useState(urlQuery);
  const [debounced, setDebounced] = useState(urlQuery);
  const [filtersOpen, setFiltersOpen] = useState(false);
  const [priceFor, setPriceFor] = useState<Product | null>(null);
  const searchRef = useRef<HTMLInputElement>(null);
  const lastWrittenQuery = useRef(urlQuery);

  useEffect(() => {
    const timer = setTimeout(() => setDebounced(term), 100);
    return () => clearTimeout(timer);
  }, [term]);

  // Back/forward or a link with another ?q= replaces the local draft; our own
  // URL writes are ignored so typing never jumps the caret.
  useEffect(() => {
    if (urlQuery === lastWrittenQuery.current) return;
    lastWrittenQuery.current = urlQuery;
    setTerm(urlQuery);
    setDebounced(urlQuery);
  }, [urlQuery]);

  // The settled query goes into the URL once, not on every keystroke: a
  // navigation per letter re-rendered the page and fought the caret.
  useEffect(() => {
    if (debounced === lastWrittenQuery.current) return;
    lastWrittenQuery.current = debounced;
    const next = new URLSearchParams(params);
    if (debounced) next.set('q', debounced);
    else next.delete('q');
    setParams(next, { replace: true });
  }, [debounced, params, setParams]);

  // «/» from anywhere on the page (not while typing elsewhere or inside a sheet) jumps to search.
  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== '/' || event.ctrlKey || event.metaKey || event.altKey || event.isComposing) return;
      const target = event.target as HTMLElement | null;
      const tag = target?.tagName;
      if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || target?.isContentEditable) return;
      if (target instanceof Element && target.closest('[role="dialog"]')) return;
      event.preventDefault();
      searchRef.current?.focus();
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, []);

  const clearSearch = () => {
    setTerm('');
    setDebounced('');
    lastWrittenQuery.current = '';
    const next = new URLSearchParams(params);
    next.delete('q');
    setParams(next, { replace: true });
    searchRef.current?.focus();
  };

  const products = useLiveQuery(() => listProducts(), []);
  const levels = useLiveQuery(() => listStockLevels(), []);
  const brands = useLiveQuery(() => listBrands(), []);
  const categories = useLiveQuery(() => listCategories(), []);
  const locations = useLiveQuery(() => listLocations(), []);

  const brandId = params.get('brand') ?? '';
  const categoryId = params.get('category') ?? '';
  const locationId = params.get('location') ?? '';
  const state = params.get('state') ?? '';
  const rawSort = (params.get('sort') as SortKey | null) ?? 'name';
  // The value sort compares hidden cost prices, so while the lock is on the
  // page stays on name order (the option also disappears from the filter sheet).
  const sort: SortKey = rawSort === 'value' && !costVisible ? 'name' : rawSort;

  const totals = useMemo(() => productTotals(levels ?? []), [levels]);
  const totalsByLocation = useMemo(() => {
    const map = new Map<string, number>();
    for (const level of levels ?? []) {
      map.set(`${level.productId}\u0000${level.locationId}`, level.qty);
    }
    return map;
  }, [levels]);

  const index = useMemo(() => {
    const brandNames = new Map((brands ?? []).map((b) => [b.id, b.name]));
    const categoryNames = new Map((categories ?? []).map((c) => [c.id, c.name]));
    return buildSearchIndex(
      (products ?? []).map((p) => ({
        id: p.id,
        name: p.name,
        variant: p.variant,
        family: p.family,
        code: p.code,
        barcodes: p.barcodes,
        brandName: p.brandId ? brandNames.get(p.brandId) : undefined,
        categoryName: p.categoryId ? categoryNames.get(p.categoryId) : undefined,
      })),
    );
  }, [products, brands, categories]);

  const productMap = useMemo(() => new Map((products ?? []).map((p) => [p.id, p])), [products]);

  const rows = useMemo(() => {
    const all = products ?? [];
    let list: Product[] = all;
    const searched = searchIndex(index, debounced, 5000);
    if (debounced.trim()) {
      list = searched.map((id) => productMap.get(id)).filter((p): p is Product => p != null);
    }
    if (brandId) list = list.filter((p) => p.brandId === brandId);
    if (categoryId) list = list.filter((p) => p.categoryId === categoryId);
    if (locationId) {
      list = list.filter((p) => (totalsByLocation.get(`${p.id}\u0000${locationId}`) ?? 0) > 0);
    }
    if (state) {
      list = list.filter((p) => stockState(totals.get(p.id) ?? 0, p.minStock) === state);
    }
    if (sort === 'qty') {
      list = [...list].sort((a, b) => (totals.get(b.id) ?? 0) - (totals.get(a.id) ?? 0));
    } else if (sort === 'value') {
      list = [...list].sort(
        (a, b) => (totals.get(b.id) ?? 0) * b.buyPrice - (totals.get(a.id) ?? 0) * a.buyPrice,
      );
    }
    return list;
  }, [products, index, debounced, productMap, brandId, categoryId, locationId, state, sort, totals, totalsByLocation]);

  const scrollRef = useRef<HTMLDivElement>(null);
  const virtualizer = useVirtualizer({
    count: rows.length,
    getScrollElement: () => scrollRef.current,
    estimateSize: () => 68,
    overscan: 10,
  });

  // A new search/filter/sort starts from the top of the list; before this the
  // virtualizer kept the old scroll offset and showed the middle of the results.
  const listKey = `${debounced}\u0000${brandId}\u0000${categoryId}\u0000${locationId}\u0000${state}\u0000${sort}`;
  useLayoutEffect(() => {
    const scroller = scrollRef.current;
    if (!scroller) return;
    scroller.scrollTop = 0;
    // The test double has no scrollToOffset; the real virtualizer does.
    const virtual = virtualizer as { scrollToOffset?: (offset: number) => void };
    virtual.scrollToOffset?.(0);
  }, [listKey, virtualizer]);

  if (!products || !levels) return <p className="text-crate">{fa.common.loading}</p>;

  const setParam = (key: string, value: string) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    setParams(next, { replace: true });
  };

  const activeFilters =
    [brandId, categoryId, locationId, state].filter(Boolean).length + (sort !== 'name' ? 1 : 0);

  const brandName = (brands ?? []).find((b) => b.id === brandId)?.name;
  const categoryName = (categories ?? []).find((c) => c.id === categoryId)?.name;
  const locationName = (locations ?? []).find((l) => l.id === locationId)?.name;

  return (
    <div className="flex h-[calc(100dvh-12.5rem)] flex-col gap-3 lg:h-[calc(100dvh-9rem)]">
      <div className="flex items-center gap-2">
        <div
          className={cn(
            'group relative flex h-11 shrink items-center rounded-full border border-line bg-paper text-ink',
            'transition-[width,border-color,box-shadow] duration-200 ease-out motion-reduce:transition-none',
            'hover:border-crate/40 focus-within:border-basin focus-within:ring-2 focus-within:ring-basin/15',
            'w-40 focus-within:w-44 sm:w-52 sm:focus-within:w-64',
          )}
        >
          <Search
            aria-hidden="true"
            className="pointer-events-none absolute start-3 size-[1.05rem] text-crate transition-colors group-focus-within:text-basin"
          />
          <input
            ref={searchRef}
            type="search"
            value={term}
            onChange={(event) => setTerm(event.target.value)}
            onKeyDown={(event) => {
              if (event.key === 'Enter') {
                event.preventDefault();
                setDebounced(term);
                event.currentTarget.blur();
              } else if (event.key === 'Escape') {
                event.preventDefault();
                if (term) clearSearch();
                else event.currentTarget.blur();
              }
            }}
            placeholder={fa.products.searchPlaceholder}
            inputMode="search"
            enterKeyHint="search"
            autoComplete="off"
            autoCorrect="off"
            autoCapitalize="none"
            spellCheck={false}
            aria-label={fa.actions.search}
            className="h-full w-full appearance-none rounded-full bg-transparent ps-9 pe-9 text-[0.9rem] font-medium text-ink outline-none placeholder:text-crate/80 [&::-webkit-search-cancel-button]:hidden [&::-webkit-search-decoration]:hidden"
          />
          {term ? (
            <button
              type="button"
              aria-label={fa.actions.clear}
              onClick={clearSearch}
              className="absolute end-1.5 flex size-8 items-center justify-center rounded-full text-crate transition-colors hover:bg-frost hover:text-ink active:bg-line/50"
            >
              <X className="size-4" />
            </button>
          ) : (
            <kbd
              aria-hidden="true"
              className="pointer-events-none absolute end-3 hidden h-5 min-w-5 items-center justify-center rounded-md border border-line bg-frost px-1 text-[0.7rem] font-semibold leading-none text-crate transition-opacity group-focus-within:opacity-0 sm:flex"
            >
              /
            </kbd>
          )}
        </div>
        <div className="ms-auto flex shrink-0 items-center gap-1.5 sm:gap-2">
          <Button
            variant="secondary"
            onClick={() => setFiltersOpen(true)}
            aria-label={fa.products.filterState}
            className={cn('h-11 px-3', activeFilters > 0 && 'border-basin text-basin')}
          >
            <Filter className="size-5" />
            {activeFilters > 0 ? <span className="tnum">{formatQty(activeFilters)}</span> : null}
          </Button>
          <Button size="icon" className="size-11" onClick={() => navigate('/products/new')} aria-label={fa.products.new}>
            <Plus className="size-5" />
          </Button>
        </div>
      </div>

      {activeFilters > 0 ? (
        <div className="flex flex-wrap gap-2">
          {brandName ? <Chip label={brandName} onClear={() => setParam('brand', '')} /> : null}
          {categoryName ? <Chip label={categoryName} onClear={() => setParam('category', '')} /> : null}
          {locationName ? <Chip label={locationName} onClear={() => setParam('location', '')} /> : null}
          {state ? <Chip label={stateLabel(state)} onClear={() => setParam('state', '')} /> : null}
          {sort !== 'name' ? (
            <Chip
              label={sort === 'qty' ? fa.products.sortQty : fa.products.sortValue}
              onClear={() => setParam('sort', '')}
            />
          ) : null}
        </div>
      ) : null}

      <p className="px-1 text-[0.9rem] text-crate">
        {formatQty(rows.length)} {fa.products.countLabel}
      </p>

      {rows.length === 0 ? (
        <EmptyState
          icon={debounced ? <SearchX className="size-7" /> : <PackageOpen className="size-7" />}
          message={debounced ? fa.empty.search : fa.empty.products}
          action={<Button onClick={() => navigate('/products/new')}>{fa.products.new}</Button>}
        />
      ) : (
        <div
          ref={scrollRef}
          className="min-h-0 flex-1 overflow-y-auto overscroll-contain rounded-card border border-line bg-paper"
        >
          <div className="relative w-full" style={{ height: virtualizer.getTotalSize() }}>
            {virtualizer.getVirtualItems().map((item) => {
              const product = rows[item.index];
              if (!product) return null;
              const total = totals.get(product.id) ?? 0;
              return (
                <div
                  key={item.key}
                  className="absolute inset-x-0 top-0"
                  style={{ height: item.size, transform: `translateY(${item.start}px)` }}
                >
                  <ProductRow
                    product={product}
                    total={total}
                    brandName={
                      product.brandId
                        ? (brands ?? []).find((b) => b.id === product.brandId)?.name
                        : undefined
                    }
                    categoryName={
                      product.categoryId
                        ? (categories ?? []).find((c) => c.id === product.categoryId)?.name
                        : undefined
                    }
                    onOpen={() => navigate(`/products/${product.id}`)}
                    onEdit={() => navigate(`/products/${product.id}/edit`)}
                    onPrice={() => setPriceFor(product)}
                  />
                </div>
              );
            })}
          </div>
        </div>
      )}

      {priceFor ? (
        <PriceEditSheet
          key={priceFor.id}
          product={priceFor}
          onClose={() => setPriceFor(null)}
        />
      ) : null}

      <Sheet open={filtersOpen} onOpenChange={setFiltersOpen}>
        <SheetContent title={fa.products.title}>
          <div className="space-y-3">
            <Select
              value={sort}
              onValueChange={(value) => setParam('sort', value === 'name' ? '' : value)}
              options={[
                { value: 'name', label: fa.products.sortName },
                { value: 'qty', label: fa.products.sortQty },
                ...(costVisible ? [{ value: 'value', label: fa.products.sortValue }] : []),
              ]}
              aria-label={fa.products.sort}
            />
            {(brands ?? []).length > 0 ? (
              <Select
                value={brandId}
                onValueChange={(value) => setParam('brand', value)}
                allowEmpty
                options={(brands ?? []).map((b) => ({ value: b.id, label: b.name }))}
                placeholder={fa.products.filterBrand}
              />
            ) : null}
            {(categories ?? []).length > 0 ? (
              <Select
                value={categoryId}
                onValueChange={(value) => setParam('category', value)}
                allowEmpty
                options={(categories ?? []).map((c) => ({ value: c.id, label: c.name }))}
                placeholder={fa.products.filterCategory}
              />
            ) : (
              <p className="rounded-input border border-dashed border-line bg-frost/60 px-3 py-2 text-[0.85rem] leading-relaxed text-crate">
                {fa.products.noCategoriesFilterHint}
              </p>
            )}
            {(locations ?? []).length > 0 ? (
              <Select
                value={locationId}
                onValueChange={(value) => setParam('location', value)}
                allowEmpty
                options={(locations ?? []).map((l) => ({ value: l.id, label: l.name }))}
                placeholder={fa.products.filterLocation}
              />
            ) : null}
            <Select
              value={state}
              onValueChange={(value) => setParam('state', value)}
              allowEmpty
              options={[
                { value: 'ok', label: fa.products.inStock },
                { value: 'low', label: fa.dashboard.lowStock },
                { value: 'out', label: fa.dashboard.outOfStock },
              ]}
              placeholder={fa.products.filterState}
            />
            <div className="flex gap-2 pt-2">
              <Button
                variant="secondary"
                block
                onClick={() => {
                  setTerm('');
                  setDebounced('');
                  setParams(new URLSearchParams(), { replace: true });
                  setFiltersOpen(false);
                }}
              >
                {fa.actions.clear}
              </Button>
              <Button block onClick={() => setFiltersOpen(false)}>
                {fa.actions.done}
              </Button>
            </div>
          </div>
        </SheetContent>
      </Sheet>
    </div>
  );
}

function stateLabel(state: string): string {
  if (state === 'low') return fa.dashboard.lowStock;
  if (state === 'out') return fa.dashboard.outOfStock;
  return fa.products.inStock;
}

function Chip({ label, onClear }: { label: string; onClear: () => void }) {
  return (
    <button
      type="button"
      onClick={onClear}
      className="flex h-9 items-center gap-1 rounded-full border border-line bg-paper px-3 text-[0.85rem] text-ink hover:bg-frost active:bg-line/40"
    >
      {label}
      <X className="size-4 text-crate" />
    </button>
  );
}

function ProductRow({
  product,
  total,
  brandName,
  categoryName,
  onOpen,
  onEdit,
  onPrice,
}: {
  product: Product;
  total: number;
  brandName?: string;
  categoryName?: string;
  onOpen: () => void;
  onEdit: () => void;
  onPrice: () => void;
}) {
  return (
    <div className="flex h-[68px] w-full items-center gap-2 border-b border-line ps-4 pe-1 hover:bg-frost/60">
      <button
        type="button"
        onClick={onOpen}
        className="flex min-w-0 flex-1 items-center gap-3 text-start"
      >
        <ProductThumb productId={product.id} />
        <div className="min-w-0 flex-1">
          <p className="truncate font-medium text-ink">
            {displayProductName(product.name)}
            {product.variant ? <span className="font-normal text-crate"> · {product.variant}</span> : null}
          </p>
          <p className="flex items-center gap-2 text-[0.8rem] text-crate">
            {brandName ? <span className="truncate">{brandName}</span> : null}
            {categoryName ? <span className="truncate">{categoryName}</span> : null}
            <span dir="ltr" className="shrink-0">
              {product.code}
            </span>
          </p>
        </div>
        {/* Quantity and the stock bars stack vertically so the name keeps the width. */}
        <div className="flex shrink-0 flex-col items-center gap-0.5">
          <span className="tnum min-w-10 text-end text-title font-extrabold text-ink">{formatQty(total)}</span>
          <StockStack total={total} minStock={product.minStock} />
        </div>
      </button>
      <button
        type="button"
        onClick={onEdit}
        aria-label={`${fa.actions.edit} — ${displayProductName(product.name)}`}
        className="flex size-11 shrink-0 items-center justify-center rounded-input text-basin hover:bg-frost active:bg-line/40"
      >
        <Pencil className="size-5" />
      </button>
      <button
        type="button"
        onClick={onPrice}
        aria-label={`${fa.products.priceEdit} — ${displayProductName(product.name)}`}
        className="flex size-11 shrink-0 items-center justify-center rounded-input text-basin hover:bg-frost active:bg-line/40"
      >
        <Banknote className="size-5" />
      </button>
    </div>
  );
}
