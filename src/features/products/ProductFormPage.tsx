import { zodResolver } from '@hookform/resolvers/zod';
import { ImagePlus, ScanLine, Trash2 } from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Controller, useForm } from 'react-hook-form';
import { useBlocker, useNavigate, useParams, type BlockerFunction } from 'react-router-dom';
import { z } from 'zod';
import { Section } from '@/components/common/Kpi';
import { NumberField } from '@/components/common/NumberField';
import { Button } from '@/components/ui/button';
import { Field, Input, Label, Textarea } from '@/components/ui/input';
import { Select, Switch } from '@/components/ui/misc';
import {
  DuplicateCodeError,
  ProductCodeExhaustedError,
  createCategory,
  createProduct,
  deletePhoto,
  getProduct,
  listBrands,
  listCategories,
  listLocations,
  listProducts,
  putPhoto,
  updateProduct,
} from '@/db/repos';
import { applyMovement, productLevels } from '@/db/movements';
import type { Brand, Category, Location, Product } from '@/db/types';
import { matchProductByBarcode, normalizeBarcode, parseBarcodeList } from '@/domain/barcode';
import { displayProductName, formatNumber, formatQty } from '@/domain/format';
import { parseIntegerInput } from '@/domain/numbers';
import { openingPiecesFor, openingPlaceOf } from '@/domain/units';
import { fa } from '@/i18n/fa';
import { toastError, toastSuccess } from '@/lib/toast';
import { useSettings } from '@/app/settings-context';
import { Scanner } from '@/features/scan/Scanner';
import { fileToPhoto, usePhotoUrl } from './photo';

// No field blocks saving (AGENTS.md section 25): an empty name is stored empty
// and shown as «بدون نام», a missing pack size falls back to 1, and only a
// value that is not a number at all is refused so a typo cannot be saved.
const money = (message: string) =>
  z
    .string()
    .refine((v) => v.trim() === '' || (parseIntegerInput(v) ?? -1) >= 0, { message });

const schema = z.object({
  name: z.string(),
  brandId: z.string(),
  categoryId: z.string(),
  code: z.string(),
  barcodes: z.string(),
  packSize: z.string(),
  buyPrice: money(fa.products.buyPriceInvalid),
  retailPrice: money(fa.products.retailPriceInvalid),
  wholesalePrice: money(fa.products.wholesalePriceInvalid),
  note: z.string(),
  active: z.boolean(),
});

type FormValues = z.infer<typeof schema>;

const EMPTY: FormValues = {
  name: '',
  brandId: '',
  categoryId: '',
  code: '',
  barcodes: '',
  // Blank means «این کالا کارتن ندارد» (saved as 1); a literal 1 here would look
  // like a carton size the shopkeeper never entered.
  packSize: '',
  buyPrice: '',
  retailPrice: '',
  wholesalePrice: '',
  note: '',
  active: true,
};

function toDraft(values: FormValues) {
  const int = (v: string) => {
    const parsed = parseIntegerInput(v);
    return parsed == null ? undefined : parsed;
  };
  return {
    name: values.name.trim(),
    brandId: values.brandId || undefined,
    categoryId: values.categoryId || undefined,
    code: values.code || undefined,
    barcodes: parseBarcodeList(values.barcodes),
    packSize: Math.max(1, int(values.packSize) ?? 1),
    buyPrice: int(values.buyPrice) ?? 0,
    retailPrice: int(values.retailPrice) ?? 0,
    wholesalePrice: int(values.wholesalePrice),
    note: values.note || undefined,
    active: values.active,
  };
}

// Prices show grouped Persian digits from the start (۲٬۱۰۰٬۰۰۰); the stored
// value stays the parsed integer (toDraft runs every field through parseInt).
function fromProduct(product: Product): FormValues {
  return {
    name: product.name,
    brandId: product.brandId ?? '',
    categoryId: product.categoryId ?? '',
    code: product.code,
    barcodes: product.barcodes.join('\n'),
    // A product created without cartons is stored as packSize 1; showing that
    // «1» in edit mode looks like a carton size the shop never entered.
    packSize: product.packSize > 1 ? String(product.packSize) : '',
    buyPrice: formatNumber(product.buyPrice),
    retailPrice: formatNumber(product.retailPrice),
    wholesalePrice: product.wholesalePrice != null ? formatNumber(product.wholesalePrice) : '',
    note: product.note ?? '',
    active: product.active,
  };
}

export function ProductFormPage() {
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const isEdit = Boolean(id);
  const { costVisible, settings } = useSettings();
  const currency = settings.currencyLabel.trim() || fa.common.currency;
  const moneySuffix = <span className="text-[0.8rem]">{currency}</span>;

  const [brands, setBrands] = useState<Brand[]>([]);
  const [categories, setCategories] = useState<Category[]>([]);
  const [locations, setLocations] = useState<Location[]>([]);
  const [openingCartons, setOpeningCartons] = useState('');
  const [openingLoose, setOpeningLoose] = useState('');
  const [shopHasCartons, setShopHasCartons] = useState(false);
  const [openingLocationId, setOpeningLocationId] = useState('');
  const [currentLevels, setCurrentLevels] = useState<Array<{ locationId: string; qty: number }> | null>(null);
  const [newCategory, setNewCategory] = useState('');
  const [categoryBusy, setCategoryBusy] = useState(false);
  const [photoFile, setPhotoFile] = useState<File | null>(null);
  const [photoCleared, setPhotoCleared] = useState(false);
  const [saving, setSaving] = useState(false);
  const [scanOpen, setScanOpen] = useState(false);
  const [scanChecking, setScanChecking] = useState(false);
  const fileRef = useRef<HTMLInputElement>(null);

  const {
    control,
    register,
    handleSubmit,
    reset,
    setValue,
    setError,
    watch,
    formState: { errors, isDirty },
  } = useForm<FormValues>({ resolver: zodResolver(schema), defaultValues: EMPTY });

  const packSize = Math.max(1, parseIntegerInput(watch('packSize')) ?? 1);
  // The opening fields follow the chosen shelf: the shop asks for shelf pieces
  // and only shows cartons/per-carton when the shop-cartons switch is on; the
  // warehouse counts cartons, other places count pieces.
  const selectedLocation =
    locations.find((location) => location.id === openingLocationId) ?? locations[0];
  const openingPlace = selectedLocation ? openingPlaceOf(selectedLocation) : 'other';
  const openingIsWarehouse = openingPlace === 'warehouse';
  const openingIsShop = openingPlace === 'shop';
  const openingPieces = openingPiecesFor(
    openingPlace,
    openingIsShop && !shopHasCartons ? 0 : Math.max(0, parseIntegerInput(openingCartons) ?? 0),
    Math.max(0, parseIntegerInput(openingLoose) ?? 0),
    packSize,
  );
  const openingFieldLabel = openingIsWarehouse
    ? fa.products.openingWarehouse
    : openingIsShop
      ? fa.products.openingShelf
      : selectedLocation
        ? fa.products.openingAtLocation.replace('{location}', selectedLocation.name)
        : fa.products.openingStock;
  const existingPhotoUrl = usePhotoUrl(isEdit ? id : undefined, 'thumb');
  const allowLeaveRef = useRef(false);
  const hasUnsaved = isDirty || photoFile != null || photoCleared || openingPieces > 0;
  const shouldBlock = useCallback<BlockerFunction>(
    ({ currentLocation, nextLocation }) =>
      !allowLeaveRef.current &&
      hasUnsaved &&
      currentLocation.pathname !== nextLocation.pathname,
    [hasUnsaved],
  );
  const blocker = useBlocker(shouldBlock);

  useEffect(() => {
    if (blocker.state !== 'blocked') return;
    if (window.confirm(`${fa.products.discardTitle}\n\n${fa.products.discardBody}`)) {
      allowLeaveRef.current = true;
      blocker.proceed();
    } else {
      blocker.reset();
    }
  }, [blocker]);

  // Closing the tab/app has no router navigation to block; ask the browser.
  useEffect(() => {
    if (!hasUnsaved) return;
    const warn = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      event.returnValue = '';
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [hasUnsaved]);
  const previewUrl = useMemo(
    () => (photoFile ? URL.createObjectURL(photoFile) : undefined),
    [photoFile],
  );
  useEffect(() => () => { if (previewUrl) URL.revokeObjectURL(previewUrl); }, [previewUrl]);

  const handleScan = async (raw: string) => {
    setScanOpen(false);
    const code = normalizeBarcode(raw);
    if (!code) {
      toastError(fa.scan.notFound);
      return;
    }
    // Already on this product: nothing to add, and no misleading «added» toast.
    if (parseBarcodeList(watch('barcodes')).includes(code)) return;
    setScanChecking(true);
    try {
      // The same barcode on another row is a shop mistake worth stopping here.
      const others = (await listProducts()).filter((product) => product.id !== id);
      const owner = matchProductByBarcode(others, code);
      if (owner) {
        toastError(fa.scan.otherProduct.replace('{name}', displayProductName(owner.name)));
        return;
      }
      // Append to the text as typed; never rewrite what the user wrote.
      const latest = watch('barcodes');
      const next = latest.trim() ? `${latest.replace(/\s+$/, '')}\n${code}` : code;
      setValue('barcodes', next, { shouldDirty: true });
      toastSuccess(fa.scan.added);
    } finally {
      setScanChecking(false);
    }
  };

  useEffect(() => {
    void Promise.all([listBrands(), listCategories(), listLocations()]).then(
      ([b, c, l]) => {
        setBrands(b);
        setCategories(c);
        setLocations(l);
        setOpeningLocationId((current) => current || (l[0]?.id ?? ''));
      },
    );
  }, []);

  const addInlineCategory = async () => {
    const name = newCategory.trim();
    if (!name || categoryBusy) return;
    setCategoryBusy(true);
    try {
      const created = await createCategory({ name });
      setCategories(await listCategories());
      setValue('categoryId', created.id, { shouldDirty: true });
      setNewCategory('');
      toastSuccess(fa.products.categoryAdded);
    } catch (error) {
      toastError(fa.errors.title, error instanceof Error ? error.message : undefined);
    } finally {
      setCategoryBusy(false);
    }
  };

  useEffect(() => {
    if (!id) return;
    void getProduct(id).then((product) => {
      if (!product) return;
      if (product.deletedAt != null) {
        // A deleted row must not stay editable through an old bookmark; the
        // detail page explains the state and offers restore.
        allowLeaveRef.current = true;
        navigate(`/products/${id}`, { replace: true });
        return;
      }
      reset(fromProduct(product));
      void productLevels(product.id).then(setCurrentLevels);
    });
  }, [id, navigate, reset]);

  const submit = async (values: FormValues, andNext: boolean) => {
    setSaving(true);
    try {
      const draft = toDraft(values);
      let productId = id;
      if (isEdit && id) {
        await updateProduct(id, draft);
        if (photoCleared) await deletePhoto(id);
      } else {
        const created = await createProduct(draft);
        productId = created.id;
        if (openingPieces > 0 && selectedLocation) {
          await applyMovement({
            productId: created.id,
            locationId: selectedLocation.id,
            type: 'initial',
            qty: openingPieces,
            unitCost: draft.buyPrice,
          });
        }
        // Storage persistence is requested after the first product is saved.
        void navigator.storage?.persist?.();
      }

      if (photoFile && productId) {
        const { full, thumb } = await fileToPhoto(photoFile);
        await putPhoto(productId, full, thumb);
      }

      toastSuccess(fa.products.saved);
      if (andNext) {
        reset({
          ...EMPTY,
          brandId: values.brandId,
          categoryId: values.categoryId,
          packSize: values.packSize,
          buyPrice: values.buyPrice,
          retailPrice: values.retailPrice,
          wholesalePrice: values.wholesalePrice,
        });
        setOpeningCartons('');
        setOpeningLoose('');
        setShopHasCartons(false);
        setPhotoFile(null);
        setPhotoCleared(false);
        allowLeaveRef.current = false;
        return;
      }
      allowLeaveRef.current = true;
      navigate(isEdit && id ? `/products/${id}` : '/products');
    } catch (error) {
      if (error instanceof DuplicateCodeError) {
        setError('code', { message: fa.products.codeTaken });
      } else if (error instanceof ProductCodeExhaustedError) {
        setError('code', { message: fa.products.codeExhausted });
      } else {
        toastError(fa.errors.title, error instanceof Error ? error.message : undefined);
      }
    } finally {
      setSaving(false);
    }
  };

  const photoSrc = previewUrl ?? (photoCleared ? undefined : existingPhotoUrl);

  return (
    <form
      className="mx-auto max-w-[720px] pb-10"
      onSubmit={handleSubmit((values) => void submit(values, false))}
    >
      {/* Every field is visible and none is required (AGENTS.md section 25):
          the old «بیشتر» accordion hid half the form, so the whole list now
          flows in one scroll, grouped by section titles. */}
      <Section title={fa.products.sectionInfo}>
        <Field label={fa.products.name} htmlFor="name" hint={fa.products.nameHint}>
          <Input id="name" autoFocus placeholder={fa.products.namePlaceholder} {...register('name')} />
        </Field>
        <Field label={fa.common.code} htmlFor="code" hint={fa.products.codeHint}>
          <Input id="code" dir="ltr" className="text-start" {...register('code')} />
          {errors.code ? <p className="mt-1 text-[0.8rem] text-out">{errors.code.message}</p> : null}
        </Field>
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label={fa.products.filterBrand} htmlFor="brandId">
            <Controller
              control={control}
              name="brandId"
              render={({ field }) => (
                <Select
                  id="brandId"
                  value={field.value}
                  onValueChange={field.onChange}
                  allowEmpty
                  emptyLabel={fa.products.noBrand}
                  placeholder={fa.products.filterBrand}
                  options={brands.map((b) => ({ value: b.id, label: b.name }))}
                />
              )}
            />
          </Field>
          <Field label={fa.products.filterCategory} htmlFor="categoryId">
            <Controller
              control={control}
              name="categoryId"
              render={({ field }) => (
                <Select
                  id="categoryId"
                  value={field.value}
                  onValueChange={field.onChange}
                  allowEmpty
                  emptyLabel={fa.products.noCategory}
                  placeholder={fa.products.filterCategory}
                  options={categories.map((c) => ({ value: c.id, label: c.name }))}
                />
              )}
            />
            <div className="mt-2 flex items-center gap-2">
              <Input
                id="newCategoryName"
                value={newCategory}
                placeholder={fa.products.newCategoryPlaceholder}
                aria-label={fa.products.newCategoryPlaceholder}
                onChange={(event) => setNewCategory(event.target.value)}
                onKeyDown={(event) => {
                  if (event.key === 'Enter') {
                    event.preventDefault();
                    void addInlineCategory();
                  }
                }}
              />
              <Button
                type="button"
                variant="secondary"
                className="shrink-0"
                disabled={categoryBusy || !newCategory.trim()}
                onClick={() => void addInlineCategory()}
              >
                {fa.products.addCategory}
              </Button>
            </div>
          </Field>
        </div>
      </Section>

      <Section title={fa.products.sectionPrices}>
        <div className="grid gap-4 sm:grid-cols-2">
          {/* Editing an existing row would reveal its stored cost, so the field
              stays hidden while the lock is on; the form state still submits the
              untouched value. Creating starts blank, so the field stays. */}
          {!isEdit || costVisible ? (
            <NumberField
              id="buyPrice"
              label={fa.products.buyPrice}
              value={watch('buyPrice')}
              onChange={(value) => setValue('buyPrice', value, { shouldDirty: true })}
              error={errors.buyPrice?.message}
              group
              suffix={moneySuffix}
            />
          ) : null}
          <NumberField
            id="retailPrice"
            label={fa.products.retailPrice}
            value={watch('retailPrice')}
            onChange={(value) => setValue('retailPrice', value, { shouldDirty: true })}
            error={errors.retailPrice?.message}
            group
            suffix={moneySuffix}
          />
          <NumberField
            id="wholesalePrice"
            label={fa.products.wholesalePrice}
            value={watch('wholesalePrice')}
            onChange={(value) => setValue('wholesalePrice', value, { shouldDirty: true })}
            error={errors.wholesalePrice?.message}
            hint={fa.common.optional}
            group
            suffix={moneySuffix}
          />
        </div>
      </Section>

      <Section title={fa.products.sectionPack}>
        <div className="rounded-card border border-line bg-paper p-4">
          {!isEdit ? (
            <div className="mb-4">
              <Label htmlFor="openingLocation">{fa.products.openingLocation}</Label>
              <Select
                id="openingLocation"
                value={selectedLocation?.id ?? ''}
                onValueChange={setOpeningLocationId}
                options={locations.map((l) => ({ value: l.id, label: l.name }))}
                placeholder={fa.stock.location}
              />
            </div>
          ) : null}
          {isEdit ? (
            <>
              <div className="mb-4">
                <Label>{fa.products.currentStock}</Label>
                {currentLevels === null ? null : currentLevels.length === 0 ? (
                  <p className="mb-0 mt-1 text-[0.9rem] text-crate">{fa.products.noLocation}</p>
                ) : (
                  <ul className="mt-1 divide-y divide-line overflow-hidden rounded-input border border-line">
                    {currentLevels.map((level) => (
                      <li key={level.locationId} className="flex items-center justify-between gap-3 px-3 py-2">
                        <span className="text-ink">
                          {locations.find((location) => location.id === level.locationId)?.name ??
                            fa.common.unknown}
                        </span>
                        <span className="tnum font-extrabold text-ink">
                          {formatQty(level.qty)}{' '}
                          <span className="text-[0.9rem] font-normal text-crate">{fa.common.pieces}</span>
                        </span>
                      </li>
                    ))}
                  </ul>
                )}
                <p className="mb-0 mt-2 text-[0.8rem] text-crate">{fa.products.stockEditHint}</p>
              </div>
              <NumberField
                id="packSize"
                label={fa.products.packSize}
                value={watch('packSize')}
                onChange={(value) => setValue('packSize', value, { shouldDirty: true })}
                placeholder={fa.products.packSizeNone}
                hint={fa.products.packSizeHint}
              />
            </>
          ) : openingIsShop ? (
            <>
              <NumberField
                id="openingQty"
                label={openingFieldLabel}
                value={openingLoose}
                onChange={setOpeningLoose}
              />
              <div className="mt-4 flex items-center gap-3">
                <div className="min-w-0 flex-1">
                  <Label htmlFor="shopHasCartons">{fa.products.shopHasCartons}</Label>
                  <p className="mb-0 mt-1 text-[0.85rem] text-crate">
                    {fa.products.shopHasCartonsHint}
                  </p>
                </div>
                <Switch
                  id="shopHasCartons"
                  checked={shopHasCartons}
                  onCheckedChange={setShopHasCartons}
                  label={fa.products.shopHasCartons}
                />
              </div>
              {shopHasCartons ? (
                <>
                  <NumberField
                    id="packSize"
                    className="mt-4"
                    label={fa.products.packSize}
                    value={watch('packSize')}
                    onChange={(value) => setValue('packSize', value, { shouldDirty: true })}
                    placeholder={fa.products.packSizeNone}
                    hint={fa.products.packSizeHint}
                  />
                  <NumberField
                    id="openingCartons"
                    className="mt-4"
                    label={fa.stock.cartons}
                    value={openingCartons}
                    onChange={setOpeningCartons}
                  />
                </>
              ) : null}
            </>
          ) : (
            <>
              <NumberField
                id="packSize"
                label={fa.products.packSize}
                value={watch('packSize')}
                onChange={(value) => setValue('packSize', value, { shouldDirty: true })}
                placeholder={fa.products.packSizeNone}
                hint={fa.products.packSizeHint}
              />
              <NumberField
                id="openingQty"
                className="mt-4"
                label={openingFieldLabel}
                value={openingIsWarehouse ? openingCartons : openingLoose}
                onChange={openingIsWarehouse ? setOpeningCartons : setOpeningLoose}
              />
            </>
          )}
          {!isEdit ? (
            <p className="mb-0 mt-3 text-crate">
              {fa.stock.liveTotal}:{' '}
              <span className="tnum font-extrabold text-ink">{formatQty(openingPieces)}</span>{' '}
              <span className="text-[0.9rem]">{fa.common.pieces}</span>
            </p>
          ) : null}
        </div>
      </Section>

      <Section title={fa.products.sectionMedia}>
        <div className="mb-4 rounded-card border border-line bg-paper p-4">
          <Label>{fa.common.photo}</Label>
          <div className="mt-2 flex items-center gap-3">
            {photoSrc ? (
              <img src={photoSrc} alt="" className="size-20 rounded-thumb object-cover" />
            ) : (
              <div className="flex size-20 items-center justify-center rounded-thumb bg-frost text-crate">
                <ImagePlus className="size-6" />
              </div>
            )}
            <div className="flex flex-col gap-2">
              <Button
                type="button"
                variant="secondary"
                size="sm"
                onClick={() => fileRef.current?.click()}
              >
                {fa.products.photoAdd}
              </Button>
              {photoSrc ? (
                <Button
                  type="button"
                  variant="ghost"
                  size="sm"
                  onClick={() => {
                    setPhotoFile(null);
                    setPhotoCleared(true);
                  }}
                >
                  <Trash2 className="size-4" />
                  {fa.products.photoRemove}
                </Button>
              ) : null}
            </div>
          </div>
          <input
            ref={fileRef}
            type="file"
            accept="image/*"
            capture="environment"
            className="hidden"
            onChange={(event) => {
              const file = event.target.files?.[0];
              if (file) {
                setPhotoFile(file);
                setPhotoCleared(false);
              }
            }}
          />
          <p className="mt-2 text-[0.8rem] text-crate">{fa.products.photoHint}</p>
        </div>

        <div className="grid gap-4 sm:grid-cols-2">
          <Field label={fa.products.barcodes} htmlFor="barcodes" hint={fa.products.barcodesHint}>
            <Textarea
              id="barcodes"
              dir="ltr"
              className="text-start"
              placeholder={fa.products.barcodePlaceholder}
              {...register('barcodes')}
            />
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="mt-2"
              onClick={() => setScanOpen(true)}
            >
              <ScanLine className="size-4" />
              {fa.scan.addWithCamera}
            </Button>
          </Field>
          <Field label={fa.common.note} htmlFor="note">
            <Textarea id="note" {...register('note')} />
          </Field>
        </div>

        <div className="mb-4 flex items-center gap-3">
          <input
            id="active"
            type="checkbox"
            className="size-5"
            checked={watch('active')}
            onChange={(event) => setValue('active', event.target.checked, { shouldDirty: true })}
          />
          <Label htmlFor="active" className="mb-0">
            {fa.products.active}
          </Label>
        </div>
      </Section>

      <div className="flex flex-wrap gap-2">
        <Button type="submit" disabled={saving || scanChecking}>
          {fa.actions.save}
        </Button>
        {!isEdit ? (
          <Button
            type="button"
            variant="secondary"
            disabled={saving || scanChecking}
            onClick={handleSubmit((values) => void submit(values, true))}
          >
            {fa.actions.saveAndNext}
          </Button>
        ) : (
          <Button type="button" variant="secondary" onClick={() => navigate(`/products/${id}`)}>
            {fa.actions.cancel}
          </Button>
        )}
      </div>

      <Scanner open={scanOpen} onClose={() => setScanOpen(false)} onResult={(code) => void handleScan(code)} />
    </form>
  );
}
