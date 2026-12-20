/** Pack helpers - AGENTS.md section 6: storage is always pieces. */
import { normalizeFa } from './normalizeFa';
import { MAX_QTY } from './numbers';

export interface PacksAndPieces {
  packs: number;
  pieces: number;
}

/** packs × packSize + pieces. Both arguments are non-negative integers. */
export function piecesFrom(packs: number, pieces: number, packSize: number): number {
  const size = Number.isFinite(packSize) && packSize >= 1 ? Math.round(packSize) : 1;
  const p = Number.isFinite(packs) ? Math.round(packs) : 0;
  const q = Number.isFinite(pieces) ? Math.round(pieces) : 0;
  return Math.min(MAX_QTY, p * size + q);
}

/**
 * Splits a total piece count into packs + pieces.
 * packSize = 1 always yields `pieces` only, so single-piece goods show a plain number.
 */
export function splitPieces(total: number, packSize: number): PacksAndPieces {
  const size = Number.isFinite(packSize) && packSize >= 1 ? Math.round(packSize) : 1;
  const value = Number.isFinite(total) ? Math.round(total) : 0;
  if (size <= 1) return { packs: 0, pieces: value };
  const sign = value < 0 ? -1 : 1;
  const abs = Math.abs(value);
  return { packs: sign * Math.floor(abs / size), pieces: sign * (abs % size) };
}

/** cartons × perCarton + loose pieces. All arguments are non-negative integers. */
export function cartonPieces(cartons: number, perCarton: number, pieces: number): number {
  const c = Number.isFinite(cartons) ? Math.max(0, Math.round(cartons)) : 0;
  const s = Number.isFinite(perCarton) ? Math.max(0, Math.round(perCarton)) : 0;
  const p = Number.isFinite(pieces) ? Math.max(0, Math.round(pieces)) : 0;
  // Same business ceiling as Android's `cartonPieces`; Infinity also lands here.
  return Math.min(MAX_QTY, c * s + p);
}

/**
 * What the opening-stock fields count for the chosen shelf: the shop asks for
 * cartons + shelf pieces, the warehouse for cartons only, any other place for
 * pieces only.
 */
export type OpeningPlace = 'shop' | 'warehouse' | 'other';

export function openingPlaceOf(location: { id: string; name: string }): OpeningPlace {
  if (location.id === 'loc-shop' || normalizeFa(location.name) === 'مغازه') return 'shop';
  if (location.id === 'loc-warehouse' || normalizeFa(location.name) === 'انبار') return 'warehouse';
  return 'other';
}

/** Total pieces for the opening fields of the chosen place. */
export function openingPiecesFor(
  place: OpeningPlace,
  cartons: number,
  pieces: number,
  packSize: number,
): number {
  if (place === 'warehouse') return cartonPieces(cartons, packSize, 0);
  if (place === 'shop') return cartonPieces(cartons, packSize, pieces);
  return cartonPieces(0, packSize, pieces);
}

/** Short Persian-ish text for a quantity, e.g. "۳ کارتن + ۴". */
export function describePieces(total: number, packSize: number, packLabel: string): string {
  const { packs, pieces } = splitPieces(total, packSize);
  if (packSize <= 1) return String(total);
  if (packs === 0) return String(pieces);
  if (pieces === 0) return `${packs} ${packLabel}`;
  return `${packs} ${packLabel} + ${pieces}`;
}
