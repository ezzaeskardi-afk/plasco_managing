import { useLiveQuery } from 'dexie-react-hooks';
import { ScanLine, Search } from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  useBlocker,
  useNavigate,
  useParams,
  useSearchParams,
  type BlockerFunction,
} from 'react-router-dom';
import { CartonInput } from '@/components/common/CartonInput';
import { Button } from '@/components/ui/button';
import { Input, Label, Textarea } from '@/components/ui/input';
import { EmptyState, Select } from '@/components/ui/misc';
import {
  InsufficientStockError,
  applyMovement,
  applyTransfer,
  productLevels,
  undoMovement,
} from '@/db/movements';
import { listLocations, listProducts, updateProduct } from '@/db/repos';
import type { MovementType } from '@/db/types';
import { matchProductByBarcode } from '@/domain/barcode';
import { clampInt, MAX_QTY, parseIntegerInput } from '@/domain/numbers';
import { buildSearchIndex, searchIndex } from '@/domain/search';
import { displayProductName, formatQty } from '@/domain/format';
import {
  bumpMovementEntry,
  entryUsesCartons,
  movementEntryPieces,
  openingPlaceOf,
  type OpeningPlace,
} from '@/domain/units';
import { fa } from '@/i18n/fa';
import { toastError, toastSuccess, toastUndo } from '@/lib/toast';
import { ProductThumb } from '@/features/products/ProductThumb';
import { Scanner } from '@/features/scan/Scanner';
import { suggestImportUndoRemainder } from '@/features/importexport/undoImport';

type Op = 'receive' | 'issue' | 'damage' | 'transfer' | 'adjust';

const OPS: readonly Op[] = ['receive', 'issue', 'damage', 'transfer', 'adjust'];

function isOp(value: string | undefined): value is Op {
  return value != null && (OPS as readonly string[]).includes(value);
}

const OP_TITLES: Record<Op, string> = {
  receive: fa.stock.receive,
  issue: fa.stock.issue,
  damage: fa.stock.damage,
  transfer: fa.stock.transfer,
  adjust: fa.stock.adjust,
};

const OP_SUCCESS: Record<Op, string> = {
  receive: fa.stock.received,
  issue: fa.stock.issued,
  damage: fa.stock.damaged,
  transfer: fa.stock.transferred,
  adjust: fa.stock.adjusted,
};

const MOVEMENT_TYPE: Record<Op, MovementType> = {
  receive: 'receive',
  issue: 'sale',
  damage: 'damage',
  transfer: 'transfer_out',
  adjust: 'adjust',
};

const LAST_LOCATION_KEY = 'plasco:last-location';

export function StockOpPage() {
  const { op: opParam } = useParams<{ op: string }>();
  const op = opParam == null ? 'receive' : isOp(opParam) ? opParam : null;
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const presetProductId = params.get('product') ?? '';

  const products = useLiveQuery(() => listProducts(), []);
  const locations = useLiveQuery(() => listLocations(), []);
  const [productId, setProductId] = useState(presetProductId);
  const [term, setTerm] = useState('');
  const [locationId, setLocationId] = useState('');
  const [toLocationId, setToLocationId] = useState('');
  const [cartonsText, setCartonsText] = useState('');
  const [perCartonText, setPerCartonText] = useState('');
  const [piecesText, setPiecesText] = useState('');
  const [shopHasCartons, setShopHasCartons] = useState(false);
  const [targetQty, setTargetQty] = useState('');
  const [currentQty, setCurrentQty] = useState<number | null>(null);
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [scanOpen, setScanOpen] = useState(false);
  // Automatic starting picks (first location and destination) are the clean
  // baseline; only a real change by the user counts as dirty (like Android).
  const [baseLocationId, setBaseLocationId] = useState('');
  const [baseToLocationId, setBaseToLocationId] = useState('');

  const product = useMemo(
    () => (products ?? []).find((p) => p.id === productId),
    [products, productId],
  );
  const productPackSize = product?.packSize ?? 1;
  const selectedLocation = useMemo(
    () => (locations ?? []).find((l) => l.id === locationId),
    [locations, locationId],
  );
  // Movement entry follows the source shelf (for transfers, the first select);
  // the destination has no effect on the fields.
  const place: OpeningPlace = selectedLocation ? openingPlaceOf(selectedLocation) : 'other';
  const cartonsActive = entryUsesCartons(place, shopHasCartons);
  const piecesActive = place !== 'warehouse';
  const cartonsEntered = parseIntegerInput(cartonsText) ?? 0;
  const perCartonEntered = parseIntegerInput(perCartonText) ?? 0;
  const piecesEntered = parseIntegerInput(piecesText) ?? 0;
  const qty = movementEntryPieces(
    place,
    shopHasCartons,
    cartonsEntered,
    piecesEntered,
    perCartonEntered,
  );
  const autoPerCarton = productPackSize > 1 ? String(productPackSize) : '';
  // Hidden fields (shop cartons while the switch is off, warehouse pieces,
  // the adjust target outside Adjust) never keep the form dirty on their own.
  const qtyDirty =
    op === 'adjust'
      ? targetQty.trim() !== ''
      : (cartonsActive && cartonsText.trim() !== '') ||
        (piecesActive && piecesText.trim() !== '') ||
        (cartonsActive && perCartonText !== autoPerCarton);
  // همان قرارداد محافظ «تغییر ذخیره‌نشده» فرم کالا و شمارش انبار.
  const dirty =
    productId !== presetProductId ||
    locationId !== baseLocationId ||
    (op === 'transfer' && toLocationId !== baseToLocationId) ||
    qtyDirty ||
    note.trim() !== '' ||
    term.trim() !== '';

  const index = useMemo(
    () =>
      buildSearchIndex(
        (products ?? []).map((p) => ({
          id: p.id,
          name: p.name,
          variant: p.variant,
          family: p.family,
          code: p.code,
          barcodes: p.barcodes,
        })),
      ),
    [products],
  );

  const results = useMemo(() => {
    if (!term.trim()) return [];
    const ids = searchIndex(index, term, 20);
    const map = new Map((products ?? []).map((p) => [p.id, p]));
    return ids.map((id) => map.get(id)).filter((p) => p != null);
  }, [index, term, products]);

  useEffect(() => {
    if (!locations || locations.length === 0) return;
    const remembered = localStorage.getItem(LAST_LOCATION_KEY);
    const initial =
      locations.find((l) => l.id === remembered)?.id ?? locations[0]?.id ?? '';
    const initialTo = locations.find((l) => l.id !== initial)?.id || initial;
    setLocationId((current) => current || initial);
    setBaseLocationId((current) => current || initial);
    setToLocationId((current) => current || initialTo);
    setBaseToLocationId((current) => current || initialTo);
  }, [locations]);

  useEffect(() => {
    if (!productId) {
      setCurrentQty(null);
      return;
    }
    // Two quick product switches must not let the first read land on the second card.
    let ignore = false;
    void productLevels(productId).then((levels) => {
      if (ignore) return;
      setCurrentQty(levels.find((l) => l.locationId === locationId)?.qty ?? 0);
    });
    return () => {
      ignore = true;
    };
  }, [productId, locationId, products]);

  // A «تعداد در کارتن» or quantity typed for one product must not survive to the
  // next one — the scan button makes switching products a one-tap action. The
  // per-carton field starts from the new product's own pack size (blank if ۱).
  useEffect(() => {
    setCartonsText('');
    setPerCartonText(productPackSize > 1 ? String(productPackSize) : '');
    setPiecesText('');
    setTargetQty('');
  }, [product?.id, productPackSize]);

  // همان محافظ نسخهٔ اندروید (`ScreenGuard`): هم تغییر ذخیره‌نشده و هم کارِ در
  // جریان جلوی خروج را می‌گیرد. خروجِ موفقِ خودِ فرم با allowLeaveRef رد می‌شود.
  const allowLeaveRef = useRef(false);
  const blocker = useBlocker(
    useCallback<BlockerFunction>(
      ({ currentLocation, nextLocation }) =>
        !allowLeaveRef.current &&
        (dirty || busy) &&
        currentLocation.pathname !== nextLocation.pathname,
      [dirty, busy],
    ),
  );

  useEffect(() => {
    if (blocker.state !== 'blocked') return;
    if (busy) {
      window.alert(`${fa.common.busyTitle}\n\n${fa.common.busyBody}`);
      blocker.reset();
      return;
    }
    if (window.confirm(`${fa.products.discardTitle}\n\n${fa.products.discardBody}`)) {
      allowLeaveRef.current = true;
      blocker.proceed();
    } else {
      blocker.reset();
    }
  }, [blocker, busy]);

  useEffect(() => {
    if (!dirty) return;
    const warn = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      event.returnValue = '';
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [dirty]);

  if (!products || !locations) return <p className="text-crate">{fa.common.loading}</p>;

  if (!op) {
    return (
      <EmptyState
        message={fa.stock.opNotFound}
        action={
          <Button variant="secondary" onClick={() => navigate(-1)}>
            {fa.actions.back}
          </Button>
        }
      />
    );
  }

  // Stock coming in can unblock an import that a previous undo had to leave half
  // done; the shopkeeper gets the offer in the same breath as the movement.
  const offerRemainderUndo = () => void suggestImportUndoRemainder();

  const handleScan = (code: string) => {
    setScanOpen(false);
    if (busy) return;
    const found = matchProductByBarcode(products, code);
    if (!found) {
      toastError(`${fa.scan.notFound} ${code}`);
      return;
    }
    setProductId(found.id);
    setTerm('');
    toastSuccess(displayProductName(found.name));
  };

  const bumpQuantity = (delta: number) => {
    if (busy) return;
    const next = bumpMovementEntry(
      place,
      shopHasCartons,
      cartonsEntered,
      piecesEntered,
      perCartonEntered,
      delta,
    );
    if (place === 'warehouse') {
      setCartonsText(next.packs === 0 ? '' : String(next.packs));
    } else {
      // The hidden shop cartons (switch off) stay untouched.
      if (cartonsActive) setCartonsText(next.packs === 0 ? '' : String(next.packs));
      setPiecesText(next.pieces === 0 ? '' : String(next.pieces));
    }
  };

  const submit = async () => {
    if (busy) return;
    if (!product) {
      toastError(fa.stock.pickProduct);
      return;
    }
    if (!locationId) {
      toastError(fa.stock.pickLocation);
      return;
    }
    if (op === 'transfer' && !toLocationId) {
      toastError(fa.stock.pickLocation);
      return;
    }
    setBusy(true);
    try {
      if (op === 'adjust') {
        // Persian/Arabic digits and separators are accepted here too.
        const rawTarget = parseIntegerInput(targetQty);
        if (rawTarget == null || rawTarget < 0) {
          toastError(fa.stock.enterQty);
          return;
        }
        const target = clampInt(rawTarget, 0, MAX_QTY);
        const levels = await productLevels(product.id);
        const current = levels.find((l) => l.locationId === locationId)?.qty ?? 0;
        const delta = target - current;
        if (delta === 0) {
          toastError(fa.stock.zeroQty);
          return;
        }
        const movement = await applyMovement({
          productId: product.id,
          locationId,
          type: 'adjust',
          qty: delta,
          note: note || undefined,
        });
        toastUndo(fa.stock.adjusted, () => undoMovement(movement.id));
        if (delta > 0) offerRemainderUndo();
      } else {
        // Cartons entered without a valid per-carton size must not be silently
        // dropped (the shop would only count shelf pieces, the warehouse zero).
        if (cartonsActive && cartonsEntered > 0 && perCartonEntered < 2) {
          toastError(fa.stock.perCartonNeeded);
          return;
        }
        if (qty <= 0) {
          toastError(fa.stock.enterQty);
          return;
        }
        if (op === 'transfer') {
          if (locationId === toLocationId) {
            toastError(fa.stock.sameLocation);
            return;
          }
          const transfer = await applyTransfer(product.id, locationId, toLocationId, qty, {
            note: note || undefined,
          });
          toastUndo(fa.stock.transferred, () => undoMovement(transfer.out.id));
          // The destination shelf gained pieces, and a block is judged per shelf.
          offerRemainderUndo();
        } else {
          const signed = op === 'receive' ? qty : -qty;
          const movement = await applyMovement({
            productId: product.id,
            locationId,
            type: MOVEMENT_TYPE[op],
            qty: signed,
            note: note || undefined,
          });
          toastUndo(OP_SUCCESS[op], () => undoMovement(movement.id));
          if (signed > 0) offerRemainderUndo();
        }
      }
      // A «تعداد در کارتن» typed over the product's own pack size is the
      // shopkeeper teaching the shelf: save it so the next entry pre-fills it.
      // Product-config only - never part of the movement itself; hidden fields
      // (shop cartons with the switch off, other shelves) never save it.
      if (
        op !== 'adjust' &&
        cartonsActive &&
        perCartonEntered >= 2 &&
        perCartonEntered !== product.packSize
      ) {
        await updateProduct(product.id, {
          packSize: perCartonEntered,
          packLabel: product.packLabel === 'عدد' ? fa.units.carton : product.packLabel,
        }).catch(() => undefined);
      }
      localStorage.setItem(LAST_LOCATION_KEY, locationId);
      allowLeaveRef.current = true;
      navigate(`/products/${product.id}`);
    } catch (error) {
      if (error instanceof InsufficientStockError) {
        toastError(
          fa.stock.insufficient,
          fa.stock.insufficientHint.replace('{available}', formatQty(error.available)),
        );
      } else {
        toastError(fa.errors.title, error instanceof Error ? error.message : undefined);
      }
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="mx-auto max-w-[720px] pb-10">
      {product ? (
        <div className="mb-4 flex items-center gap-3 rounded-card border border-line bg-paper p-3">
          <ProductThumb productId={product.id} />
          <div className="min-w-0 flex-1">
            <p className="truncate text-ink">{displayProductName(product.name)}</p>
            <p dir="ltr" className="text-start text-[0.8rem] text-crate">
              {product.code}
            </p>
          </div>
          <Button variant="secondary" size="sm" disabled={busy} onClick={() => setScanOpen(true)}>
            <ScanLine className="size-4" />
            {fa.scan.button}
          </Button>
          {!presetProductId ? (
            <Button
              variant="ghost"
              size="sm"
              disabled={busy}
              onClick={() => {
                if (busy) return;
                setProductId('');
              }}
            >
              {fa.actions.clear}
            </Button>
          ) : null}
        </div>
      ) : (
        <div className="mb-4">
          <div className="flex items-start gap-2">
            <div className="relative flex-1">
              <Search className="pointer-events-none absolute inset-y-0 start-3 my-auto size-5 text-crate" />
              <Input
                autoFocus
                value={term}
                disabled={busy}
                onChange={(event) => {
                  if (busy) return;
                  setTerm(event.target.value);
                }}
                placeholder={fa.stock.pickProduct}
                className="ps-10"
              />
            </div>
            <Button variant="secondary" disabled={busy} onClick={() => setScanOpen(true)}>
              <ScanLine className="size-5" />
              {fa.scan.button}
            </Button>
          </div>
          {term.trim() && results.length === 0 ? (
            <p className="mt-2 text-crate">{fa.empty.search}</p>
          ) : null}
          {results.length > 0 ? (
            <ul className="mt-2 max-h-72 overflow-y-auto overscroll-contain rounded-card border border-line bg-paper">
              {results.map((item) => (
                <li key={item.id}>
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => {
                      if (busy) return;
                      setProductId(item.id);
                      setTerm('');
                    }}
                    className="flex min-h-16 w-full items-center gap-3 border-b border-line px-3 text-start last:border-b-0"
                  >
                    <ProductThumb productId={item.id} />
                    <span className="min-w-0 flex-1 truncate text-ink">
                      {displayProductName(item.name)}
                    </span>
                    <span dir="ltr" className="text-[0.8rem] text-crate">
                      {item.code}
                    </span>
                  </button>
                </li>
              ))}
            </ul>
          ) : null}
        </div>
      )}

      <div className="mb-4">
        <Label htmlFor="location">
          {op === 'transfer' ? fa.stock.fromLocation : fa.stock.location}
        </Label>
        <Select
          id="location"
          value={locationId}
          disabled={busy}
          onValueChange={(value) => {
            if (busy) return;
            setLocationId(value);
          }}
          options={locations.map((l) => ({ value: l.id, label: l.name }))}
        />
        {op !== 'transfer' && currentQty != null ? (
          <p className="mt-1 text-[0.8rem] text-crate">
            {fa.stock.currentQty} <span className="tnum">{formatQty(currentQty)}</span>
          </p>
        ) : null}
      </div>

      {op === 'transfer' ? (
        <div className="mb-4">
          <Label htmlFor="toLocation">{fa.stock.toLocation}</Label>
          <Select
            id="toLocation"
            value={toLocationId}
            disabled={busy}
            onValueChange={(value) => {
              if (busy) return;
              setToLocationId(value);
            }}
            options={locations.map((l) => ({ value: l.id, label: l.name }))}
          />
        </div>
      ) : null}

      {op === 'adjust' ? (
        <div className="mb-4 rounded-card border border-line bg-paper p-4">
          <Label htmlFor="targetQty">{fa.stock.adjustTarget}</Label>
          <Input
            id="targetQty"
            inputMode="numeric"
            value={targetQty}
            disabled={busy}
            onChange={(event) => {
              if (busy) return;
              setTargetQty(event.target.value);
            }}
            placeholder="۰"
          />
          <p className="mt-2 text-[0.8rem] text-crate">{fa.stock.adjustHelp}</p>
        </div>
      ) : (
        <div className="mb-4 rounded-card border border-line bg-paper p-4">
          <CartonInput
            place={place}
            locationName={selectedLocation?.name ?? ''}
            shopHasCartons={shopHasCartons}
            onShopHasCartonsChange={(value) => {
              if (busy) return;
              setShopHasCartons(value);
            }}
            cartons={cartonsText}
            perCarton={perCartonText}
            pieces={piecesText}
            onCartonsChange={(value) => {
              if (busy) return;
              setCartonsText(value);
            }}
            onPerCartonChange={(value) => {
              if (busy) return;
              setPerCartonText(value);
            }}
            onPiecesChange={(value) => {
              if (busy) return;
              setPiecesText(value);
            }}
            onBump={bumpQuantity}
            disabled={busy}
          />
        </div>
      )}

      <div className="mb-6">
        <Label htmlFor="note">{fa.stock.reason}</Label>
        <Textarea
          id="note"
          value={note}
          disabled={busy}
          onChange={(event) => {
            if (busy) return;
            setNote(event.target.value);
          }}
          className="min-h-16"
        />
      </div>

      <div className="flex gap-2">
        <Button
          className="flex-1"
          disabled={busy || !product || !locationId || (op === 'transfer' && !toLocationId)}
          onClick={() => void submit()}
        >
          {OP_TITLES[op] ?? fa.stock.receive}
        </Button>
        <Button variant="secondary" disabled={busy} onClick={() => navigate(-1)}>
          {fa.actions.cancel}
        </Button>
      </div>

      {!product && !term.trim() ? <EmptyState message={fa.stock.pickProduct} /> : null}

      <Scanner open={scanOpen} onClose={() => setScanOpen(false)} onResult={handleScan} />
    </div>
  );
}
