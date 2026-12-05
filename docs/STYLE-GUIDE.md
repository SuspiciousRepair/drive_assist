# UI Style Guide

Decisions made while working through the recharge stats screen on
2026-09-13, generalized so the next screen doesn't have to re-derive them
or (worse) invent a fourth inconsistent version. Each rule names the
actual class/method to use — if you're about to write a one-off that does
the same thing differently, that's the signal to stop and reuse instead.

## Numbers and units

**A unit is always smaller and dimmer than the value it's attached to.**
This is a rule for every screen, card, dialog and chart label that shows a
number with a unit — no exceptions for "small" places. Never build it as
one plain concatenated string (`"20.3 kWh"` as a single
`TextView.setText`, or `String.format("%.1f kW", v)` handed to a view) —
that renders the unit at the same size and weight as the number, which
reads as "these two things matter equally" when they don't.

A unit here is anything after (or before) the number that names what it
counts: kWh, kW, km, km/h, %, °, h and m in a duration, the currency
symbol. The helper for each:

| Shows | Helper |
|---|---|
| `20.3 kWh`, `4.2 kW`, `12 km` | `Style.valueWithUnit` |
| `24% → 100%` | `Style.percentRange` |
| `27° → 31°` (any from → to) | `Style.rangeWithUnit` |
| `3h 12m`, `44m` | `Style.durationWithUnits` |
| `R$ 35,40` (symbol first) | `Style.moneyWithUnit` |
| a ready text: `7 h 40 min`, `24 – 25 °C` | `Style.unitsDimmed` |
| anything else after a number | `Style.appendUnit` |

On a `Canvas` (chart labels, value boxes) draw the unit with its own
`Paint`: the number's text size × the unit scale, in `Style.TEXT_DIM`.
`ChargeDetailChartView`'s value box is the example. Axis tick labels are
the one exception: they are already small and dim as a whole.

Use `Style.valueWithUnit(number, numberColor, unit, unitScale)`:
- `numberColor`: the color the value itself should render in (`null` to
  inherit whatever the TextView's own color is set to).
- `unitScale`: `Style.UNIT_SCALE_HERO` (0.40) for a large standalone
  figure (a card's headline number), `Style.UNIT_SCALE_ROW` (0.68) for a
  smaller inline one (a session-list row, a live status line).

Money always uses the driver's chosen symbol (Config → Elements →
Localization): `Style.moneyWithUnit` on screen, `Prefs.formatMoney` /
`Prefs.formatMoneyPerKwh` where only plain text works (a CSV, a dim
sub-line that is already all small). Never write "R$" as a literal.

## Charging: AC vs DC

**Color and icon alone carry the meaning. No "AC"/"DC" text on a session
card** — the one place that still needs it is a legend where two colors
sit side by side with nothing else to tell them apart
(`ChargeStatsView.legend()`, next to the battery-range chart).

| | Color | Icon |
|---|---|---|
| AC | `Style.ACCENT` (blue) | `R.drawable.ic_power_plug` |
| DC (fast charge) | `Style.GOOD` (green) | `R.drawable.ic_ev_plug_ccs2` |

`Style.GOOD` (`0xFF43A047`) was added for this — before it existed, three
different files had independently invented three different, mutually
inconsistent schemes (blue/orange, green/orange, blue/purple). Test with
`ChargeSession.Summary.isDcfc()`; when charge voltage isn't known at all,
fall back to `Style.TEXT_DIM` rather than guessing AC or DC.

## Card spacing

**The main screen sets the spacing; every other screen follows it.** The
main screen uses the same tight rhythm as CarPlay on this panel, so the
two look alike when the driver goes from one to the other:

| Where | Value | Constant |
| --- | --- | --- |
| Between two stacked cards | 10 | `Style.CARD_GAP_DP` |
| Between two columns of cards | 10 | `Style.COLUMN_GAP_DP` |
| Left rail to the first card | 10 | `Style.COLUMN_GAP_DP` |
| Last column to the screen edge | 10 | `Style.COLUMN_GAP_DP` |
| Cards to the bottom edge | 10 | `Style.CARD_GAP_DP` |
| Left rail width / edge inset | 110 / 6 | `ComfortActivity.SIDEBAR_WIDTH_DP`, `SIDEBAR_EDGE_MARGIN_DP` |

The gap between cards is smaller than the padding inside a card, on
purpose. The cards are solid shapes on an open background, so a thin gap
is enough to separate them, and the space goes to the content.

**Use `Style.CARD_GAP_DP` (10) for the gap between stacked cards and
`Style.COLUMN_GAP_DP` (10) between columns of cards — not a fresh literal.**
Before these existed, every screen picked its own number (12/14/16/20dp all
appeared for the same conceptual gap), which is what read as *erratic*
rather than merely "two deliberately different values" (found live on the
Home screen, 2026-09-13). `ChargeStatsView.chargeRow`'s 14dp internal
padding is still its own number, not yet folded into a shared constant —
internal padding and inter-card gap are different concerns, only the
latter is standardized so far. Not yet backfilled everywhere —
DailyStatsView's session cards predate this and are a known follow-up, not
a contradiction of it.

## Column-flow card layouts

A dashboard of differently-sized, differently-important cards (Home
screen's Clima/Portão/Turbo/etc.) should flow into columns like HTML
multi-column text — fill a column top to bottom in priority order, start a
new one when the next card wouldn't fit, rather than clipping or leaving a
gap. **Use `Style.packIntoColumns(context, columns, cards, columnWidthPx,
availableHeightPx)`**, not a one-off packing loop — it's re-entrant (call
it again whenever a card's visibility or size might have changed) and
self-healing (a card that grows *after* being packed, e.g. new data
arriving, no longer requires whoever changed it to remember to repack —
one verify pass catches it automatically). See `ComfortActivity
.repackColumns()` for the calling pattern: it owns only the
screen-specific part (reading the real measured column width/height and
retrying until that's available), and hands the actual packing to the
shared function.

## Icon-only touch targets

A small glyph still needs a real touch target. Size the tappable
`LayoutParams` for a hand (≥40dp, 44dp where there's room), and let padding
inside that box control how large the glyph itself looks — the box and the
icon are two different numbers. See `ChargeStatsView.chargeRow`'s curve
icon (44dp box, 24dp glyph) for the pattern. This isn't new — CLAUDE.md's own section on
this panel's display already makes the general case (a 44dp distance is
~6mm of glass, ordinary at phone density but easy to under-size at 1:1);
this is that same rule applied specifically to icon buttons.

## In-bar labels

When a bar chart's bar represents a *span* (a time range, a SoC range),
consider drawing the span's own duration inside the bar rather than only
as a separate label. The existing implementation of this idea is
`Style.chargeRangeBar()` (draws into a Bitmap, used by the older
TelemetryActivity charge history). If another one is ever needed, extract
a shared helper instead of writing a second version of the same math.

## Stepper rows

**To pick a value from a list (an interval, a step, a level), use one row:
the name on the left, then ‹ [value] ›.** Config > Maintenance and the
window targets in Config > Doors both look like this:

```
Recharge to 100 %            ‹  [ 15 d ]  ›
Front left                   ‹  [ 50 % ]  ›
```

Use `ConfigCards.stepRow(context, label, valueBox, down, up)`:

- **One row per item, full width.** Do not put two steppers side by side.
  The value boxes then line up in one column down the card.
- **Value box:** `ConfigCards.valueBox(context, text, off)`, 220 x 52 dp,
  bold, `Style.CARD_HI` fill. The unit is smaller and dimmer than the number
  (see "Numbers and units"). `off = true` (Off, 0, "nothing") shows the
  value dim and not bold.
- **Chevrons:** plain ‹ and ›, no box or circle, in a 60 dp touch target
  (`ConfigCards.chevron`). At the end of the list the chevron is dim and
  does nothing: pass `null`, or `ConfigCards.setChevron(view, null)` after a
  step.
- **Each tap is one step**, saved at once. Do not use a typed number field
  for a value that has a fixed list: a typed value can be one the car does
  not accept (a window target of 5 did nothing).
- **A tap on the value box** may open a dialog for a value outside the list
  (Maintenance does this). Leave it out when the list is all there is.
- **A reset icon** (`ic_sync_reset`) goes between the name and ‹ only when
  the row has a factory value to go back to. Keep its place empty
  (`INVISIBLE`, not `GONE`) so the columns stay aligned.

Do not use − and + buttons in circles for this. They were tried on the
window targets and looked out of place next to the rest of Config.

## A screen changes only what changed

A page keeps its views. When data changes, only the part that shows that
data is drawn again. A tick or an event must never build a whole page again
(`removeAllViews` and build) when its data is the same: the page blinks, a
list loses its place and a map loses its picked trip.

How to do it:

- **Live car values** come from hub keys. The hub sends a key only when its
  value changed, so a view that listens to its key is already correct.
- **Numbers from `car.db` that change while you look** (today's Stats page)
  follow the same path: one function reads the database, its result goes
  into hub keys, one key per part of the page, and each card listens to its
  key. See `StatsHub`. The database stays the only truth; the keys are never
  counted a second way.
- **Numbers that change only on an edit** (a past day, the Diary) are read
  once, and read again when the edit's event arrives. The page then draws
  only the cards whose data changed: it asks `Drawn.changed(part,
  fingerprint)` before each card. See `CarDiaryView.startLoad`.
- The fingerprint (`Fingerprint.of`) must cover all that the card's drawing
  reads: its data, and any filter or date it uses. Make it on the loader
  thread, not on the UI thread.
- A setting from another screen (currency, units) is not in the fingerprint.
  A page forgets what it drew when its window comes back
  (`Drawn.forgetAll`), so it draws once with the settings of now.

## Short messages (toasts)

Use `BigToast.makeText(...)` (`util/BigToast.java`), never
`Toast.makeText(...)`. Android's own toast text is 14sp, about 2 mm tall on
this panel. `BigToast` takes the same arguments and shows 28sp text on a
card at the bottom of the screen.
