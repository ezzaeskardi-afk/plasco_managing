import { Minus, Plus } from 'lucide-react';
import { Input, Label } from '@/components/ui/input';
import { Switch } from '@/components/ui/misc';
import { StepButton } from '@/components/common/QuantityInput';
import { formatQty } from '@/domain/format';
import { parseIntegerInput } from '@/domain/numbers';
import { entryUsesCartons, movementEntryPieces, type OpeningPlace } from '@/domain/units';
import { fa } from '@/i18n/fa';

export interface CartonInputProps {
  /** Source location of the movement; fields follow it like the product form. */
  place: OpeningPlace;
  locationName: string;
  shopHasCartons: boolean;
  onShopHasCartonsChange: (value: boolean) => void;
  cartons: string;
  perCarton: string;
  pieces: string;
  onCartonsChange: (value: string) => void;
  onPerCartonChange: (value: string) => void;
  onPiecesChange: (value: string) => void;
  onBump: (delta: number) => void;
  idPrefix?: string;
  steppers?: boolean;
  disabled?: boolean;
}

/**
 * Quantity entry for a movement, following the source shelf like the new-product
 * form: the shop asks for shelf pieces and opt-in cartons, the warehouse for
 * cartons × per-carton, any other place for pieces. Only the total in pieces is
 * stored (AGENTS.md section 6).
 */
export function CartonInput({
  place,
  locationName,
  shopHasCartons,
  onShopHasCartonsChange,
  cartons,
  perCarton,
  pieces,
  onCartonsChange,
  onPerCartonChange,
  onPiecesChange,
  onBump,
  idPrefix = 'qty',
  steppers = true,
  disabled = false,
}: CartonInputProps) {
  const cartonsEntered = parseIntegerInput(cartons) ?? 0;
  const perCartonEntered = parseIntegerInput(perCarton) ?? 0;
  const piecesEntered = parseIntegerInput(pieces) ?? 0;
  const total = movementEntryPieces(
    place,
    shopHasCartons,
    cartonsEntered,
    piecesEntered,
    perCartonEntered,
  );
  const cartonsActive = entryUsesCartons(place, shopHasCartons);
  const missingPer =
    cartonsActive && (place === 'warehouse' || cartonsEntered > 0) && perCartonEntered < 2;
  const steppersEnabled = !disabled && (place !== 'warehouse' || perCartonEntered >= 2);

  const piecesField = (label: string) => (
    <div>
      <Label htmlFor={`${idPrefix}-pieces`}>{label}</Label>
      <Input
        id={`${idPrefix}-pieces`}
        inputMode="numeric"
        value={pieces}
        placeholder="۰"
        disabled={disabled}
        onChange={(event) => onPiecesChange(event.target.value)}
      />
    </div>
  );

  const perCartonField = (
    <div>
      <Label htmlFor={`${idPrefix}-per`}>{fa.stock.perCarton}</Label>
      <Input
        id={`${idPrefix}-per`}
        inputMode="numeric"
        value={perCarton}
        placeholder="۰"
        disabled={disabled}
        onChange={(event) => onPerCartonChange(event.target.value)}
      />
      {missingPer ? (
        <p className="mt-1 text-[0.8rem] text-low">{fa.stock.perCartonNeeded}</p>
      ) : null}
    </div>
  );

  const cartonsField = (label: string) => (
    <div>
      <Label htmlFor={`${idPrefix}-cartons`}>{label}</Label>
      <Input
        id={`${idPrefix}-cartons`}
        inputMode="numeric"
        value={cartons}
        placeholder="۰"
        disabled={disabled}
        onChange={(event) => onCartonsChange(event.target.value)}
      />
    </div>
  );

  return (
    <div>
      <div className="space-y-4">
        {place === 'shop' ? (
          <>
            {piecesField(fa.stock.shopShelf)}
            <div className="flex items-center gap-3">
              <div className="min-w-0 flex-1">
                <Label htmlFor={`${idPrefix}-shop-cartons`}>{fa.products.shopHasCartons}</Label>
                <p className="mb-0 mt-1 text-[0.85rem] text-crate">
                  {fa.products.shopHasCartonsHint}
                </p>
              </div>
              <Switch
                id={`${idPrefix}-shop-cartons`}
                checked={shopHasCartons}
                onCheckedChange={onShopHasCartonsChange}
                label={fa.products.shopHasCartons}
                disabled={disabled}
              />
            </div>
            {shopHasCartons ? (
              <>
                {perCartonField}
                {cartonsField(fa.stock.cartons)}
              </>
            ) : null}
          </>
        ) : place === 'warehouse' ? (
          <>
            {perCartonField}
            {cartonsField(fa.stock.warehouseCartons)}
          </>
        ) : (
          piecesField(
            locationName
              ? fa.stock.atLocation.replace('{location}', locationName)
              : fa.stock.pieces,
          )
        )}
      </div>

      <div className="mt-3 flex flex-wrap items-center justify-between gap-x-3 gap-y-2">
        <p className="text-crate">
          {fa.stock.liveTotal}:{' '}
          <span className="tnum font-extrabold text-ink">{formatQty(total)}</span>{' '}
          <span className="text-[0.9rem]">{fa.common.pieces}</span>
        </p>
        {steppers ? (
          <div className="flex items-center gap-2">
            <StepButton
              label={fa.stock.pieces}
              disabled={!steppersEnabled}
              onClick={() => onBump(-10)}
            >
              <Minus className="size-4" />
              <span className="tnum">۱۰</span>
            </StepButton>
            <StepButton
              label={fa.stock.pieces}
              disabled={!steppersEnabled}
              onClick={() => onBump(-1)}
            >
              <Minus className="size-4" />
            </StepButton>
            <StepButton
              label={fa.stock.pieces}
              disabled={!steppersEnabled}
              onClick={() => onBump(1)}
            >
              <Plus className="size-4" />
            </StepButton>
            <StepButton
              label={fa.stock.pieces}
              disabled={!steppersEnabled}
              onClick={() => onBump(10)}
            >
              <Plus className="size-4" />
              <span className="tnum">۱۰</span>
            </StepButton>
          </div>
        ) : null}
      </div>
    </div>
  );
}
