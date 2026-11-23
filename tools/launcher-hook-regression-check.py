#!/usr/bin/env python3
"""Regression guard for the OriginCeiler launcher folder-animation repair.

Static source-level invariant check (no Android/device required). It pins the
invariants introduced by the repair in CircleToSearchHook.kt:

  1. Inert at default: while the "launcher icon size" setting is at its neutral
     value (LAUNCHER_ICON_SCALE_DEFAULT) the icon-scale hooks -- View.setScaleX/Y,
     View.getScaleX/Y and ViewPropertyAnimator.setValue/getValue, all on the
     per-frame path of vivo's folder open/close animation -- must return before
     doing anything: no transform writes, no clip-flag writes, no Settings query,
     no workspace verdict walk.
  2. Non-default correctness: on a custom size the per-frame callbacks still
     re-verify the workspace verdict (so a view dragged into a folder or a drag
     layer stops being scaled, as in the stock behaviour), and no per-frame
     callback queries Settings (the scale is cached and observer-refreshed).
  3. No stale-base stomps: applyLauncherIconSize only rewrites a scale the hook
     actually owns (view scale == base * previousFactor), and the observer
     captures the previous factor before refreshing.
  4. Live setting: the cached scale is read from the launcher at attach and
     refreshed by the setting observer, so runtime changes apply without a
     launcher restart.
  5. Feature preservation: disableLauncherIconClipping keeps its exact reset set
     and ShakePhysicsHook keeps its shake/physics constants.

The script fails (exit 1) listing any violated invariant.

Usage: python3 tools/launcher-hook-regression-check.py [path-to-source-tree]
"""

import re
import sys
from pathlib import Path

HOT_HOOKS = [
    ("View.setScaleX/Y (icon size)", 'listOf("setScaleX", "setScaleY").forEach { methodName ->'),
    ("View.getScaleX/Y (icon size)", 'listOf("getScaleX", "getScaleY").forEach { methodName ->'),
    ("ViewPropertyAnimator.setValue", 'XposedBridge.hookAllMethods(animator, "setValue",'),
    ("ViewPropertyAnimator.getValue", 'XposedBridge.hookAllMethods(animator, "getValue",'),
]

GUARD = re.compile(
    r"override fun (?:before|after)HookedMethod\(param: MethodHookParam\) \{\s*\n"
    r"\s*if \((\w+) == LAUNCHER_ICON_SCALE_DEFAULT\) return"
)


def function_body(text: str, signature: str) -> str:
    """The class-level function that starts at [signature], up to the next one."""
    at = text.find(signature)
    if at < 0:
        return ""
    nxt = text.find("\n    private fun ", at + 1)
    return text[at : nxt if nxt >= 0 else len(text)]


def callback_slice(body: str, marker: str) -> str:
    """The hook callback that belongs to [marker]: from it to the next hook installation."""
    at = body.find(marker)
    if at < 0:
        return ""
    rest = body[at:]
    override = rest.find("override fun ", len(marker))
    if override < 0:
        return ""
    nxt = rest.find("XposedBridge.hookAllMethods", override)
    return rest[:nxt] if nxt >= 0 else rest


def check(tree: Path) -> list[str]:
    main = tree / "app/src/main/java/dev/unvoid/originceiler"
    text = (main / "CircleToSearchHook.kt").read_text()
    size_body = function_body(text, "    private fun hookLauncherIconSize() {")
    animator_body = function_body(text, "    private fun hookLauncherIconAnimator() {")
    observer_body = function_body(text, "    private fun installLauncherIconSizeObserver(view: View) {")
    apply_body = function_body(text, "    private fun applyLauncherIconSize(view: View, previousFactor: Float) {")
    refresh_body = function_body(text, "    private fun refreshLauncherIconScale(context: Context) {")
    failures: list[str] = []

    if not size_body or not animator_body:
        return ["hookLauncherIconSize / hookLauncherIconAnimator missing from CircleToSearchHook.kt"]

    # --- 1. inert at the neutral scale ------------------------------------
    for label, marker in HOT_HOOKS:
        body = size_body if "animator" not in marker else animator_body
        callback = callback_slice(body, marker)
        if not callback:
            failures.append(f"{label}: hook missing")
            continue
        guard = GUARD.search(callback)
        if not guard:
            failures.append(f"{label}: per-frame callback lost its inert-at-default guard")
        elif guard.group(1) != "launcherIconScalePercent":
            failures.append(f"{label}: guard checks the wrong field ({guard.group(1)})")

    attach = callback_slice(size_body, '"onAttachedToWindow",')
    if not attach:
        failures.append("icon-size attach hook: missing")
    else:
        guard_at = attach.find("if (launcherIconScalePercent == LAUNCHER_ICON_SCALE_DEFAULT) return")
        if guard_at < 0:
            failures.append("icon-size attach hook: inert-at-default guard missing")
        else:
            for call in ("disableLauncherIconClipping(view)", "applyLauncherIconSize(view"):
                call_at = attach.find(call)
                if call_at < 0 or call_at < guard_at:
                    failures.append(
                        f"icon-size attach hook: {call} still runs before the inert-at-default guard"
                    )
            for call in ("refreshLauncherIconScale(view.context)", "installLauncherIconSizeObserver(view)"):
                call_at = attach.find(call)
                if call_at < 0 or call_at > guard_at:
                    failures.append(f"icon-size attach hook: {call} must run before the inert-at-default guard")

    # --- 2. non-default correctness + cheap per-frame paths ---------------
    per_frame = (
        callback_slice(size_body, 'listOf("setScaleX", "setScaleY")')
        + callback_slice(size_body, 'listOf("getScaleX", "getScaleY")')
        + animator_body
    )
    if "Settings.Global.getInt" in per_frame:
        failures.append("per-frame icon-scale path still queries Settings.Global directly (must use the cached scale)")
    if per_frame.count("isWorkspaceLauncherIcon(") < 3:
        failures.append(
            "per-frame icon-scale path lost the workspace re-check: on a custom size a view dragged "
            "out of the workspace would keep getting scales / fake getter values"
        )

    # --- 3. no stale-base stomps ------------------------------------------
    if "previousFactor" not in apply_body:
        failures.append("applyLauncherIconSize: previous-factor ownership check missing")
    if "view.scaleX != baseX * previousFactor" not in apply_body:
        failures.append("applyLauncherIconSize: rewrite is not gated on owning the current scale")
    internal_at = apply_body.find("launcherIconInternalScale.set(true)")
    read_at = apply_body.find("view.scaleX != baseX * previousFactor")
    if internal_at < 0 or read_at < internal_at:
        failures.append("applyLauncherIconSize: ownership reads are intercepted by the module's own getter hooks")
    if "finally {\n            launcherIconInternalScale.remove()" not in apply_body:
        failures.append("applyLauncherIconSize: getter bypass is not cleared on early return")
    if "previousPercent" not in observer_body:
        failures.append("icon-size observer: previous factor is not captured before the refresh")
    if "refreshLauncherIconScale(context)" not in observer_body:
        failures.append("icon-size observer: cached scale never refreshed on a setting change")
    if "coerceIn(70, 150)" not in refresh_body:
        failures.append("refreshLauncherIconScale: 70..150 clamp lost")
    if "if (!launcherIconScaleResolved) refreshLauncherIconScale(view.context)" not in size_body:
        failures.append("icon-size attach hook: cached scale never read from the launcher")

    # --- 4. resource lookups behind an id guard -----------------------------
    for name, signature, guarded in [
        ("isWorkspaceLauncherIcon", "    private fun isWorkspaceLauncherIcon(view: View): Boolean {", "parentView.id <= 0"),
        ("isPixelHomeSurface", "    private fun isPixelHomeSurface(view: View): Boolean {", "view.id <= 0"),
    ]:
        body = function_body(text, signature)
        if "getResourceEntryName(" not in body:
            failures.append(f"{name}: resource lookup disappeared (unexpected rewrite)")
        elif guarded not in body:
            failures.append(f"{name}: getResourceEntryName runs without the id guard (throws for id-less views)")

    # --- 5. feature preservation ---------------------------------------------
    disable_body = function_body(text, "    private fun disableLauncherIconClipping(view: View) {")
    for line in ("view.clipToOutline = false", "group.clipChildren = false", "group.clipToPadding = false", "group.clipToOutline = false"):
        if line not in disable_body:
            failures.append(f"disableLauncherIconClipping: '{line}' lost")

    shake = (main / "ShakePhysicsHook.kt").read_text()
    for constant, value in [("SHAKE_THRESHOLD_G", "2.1f"), ("SHAKE_PEAKS", "3"), ("SHAKE_COOLDOWN_MS", "1200L"), ("PX_PER_METER", "600f")]:
        if f"private const val {constant} = {value}" not in shake:
            failures.append(f"ShakePhysicsHook: {constant} changed")
    for marker in ("class ShakePhysicsHook", "fun flyHome", "fun drop()", "fun unclip("):
        if marker not in shake:
            failures.append(f"ShakePhysicsHook: '{marker}' missing")
    return failures


def main() -> int:
    tree = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
    failures = check(tree)
    for failure in failures:
        print(f"FAIL {failure}")
    print(f"{len(failures)} failure(s) in {tree}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
