#!/usr/bin/env python3
"""Design sync fixes — applied while assembling the design (see assemble_design.sh).

The design parts under design/ are transport chunks of the original HTML snapshot.
Three small revisions belong to the verified design revision (hash in
design/SHA256SUMS) but are not yet part of the chunk snapshot. Each fix below is
an exact, unique replacement; a fix that is already applied is skipped, and a
fix whose target cannot be found exactly once aborts the build — the final
SHA-256 check in assemble_design.sh is the authoritative gate either way.
"""
import sys

FIXES = [
    # 1+2: rounded stroke joins on the two editor format buttons (copy, speak)
    (
        'stroke-width="2.2" stroke-linecap="round"><rect x="9" y="9" width="12" height="12" rx="2"/>',
        'stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="9" width="12" height="12" rx="2"/>',
    ),
    (
        'stroke-width="2.2" stroke-linecap="round"><path d="M11 5L6 9H2v6h4l5 4V5z"/>',
        'stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M11 5L6 9H2v6h4l5 4V5z"/>',
    ),
    # 3: re-render the workspace after a note is deleted from trash
    (
        "classList.remove('open');showSlowMoTopToast('Deleted','red');",
        "classList.remove('open');renderWorkspace();showSlowMoTopToast('Deleted','red');",
    ),
    # 5-7 (user request, v1.1.2): splash screen logo drawn smaller
    # (124px wrap / 70px svg -> 96px wrap / 54px svg). Everything else in the
    # design is untouched; the design parts themselves stay byte-identical.
    (
        ".icon-wrap{position:relative;width:124px;height:124px;",
        ".icon-wrap{position:relative;width:96px;height:96px;",
    ),
    (
        ".note-svg{position:relative;width:70px;height:70px;",
        ".note-svg{position:relative;width:54px;height:54px;",
    ),
    (
        ".note-svg svg{width:70px;height:70px;overflow:visible}",
        ".note-svg svg{width:54px;height:54px;overflow:visible}",
    ),
]

# 4: wheat mascot final path — arc-parameter separators normalised.
# The path is a 513-character SVG arc expression that is unique in the design.
# Instead of duplicating the whole literal here, it is located by its unique
# start anchor and the nine separator characters are patched by offset from
# that anchor. The surrounding structure is verified before patching; any
# mismatch aborts the build (the SHA-256 check stays the authoritative gate).
MASCOT_ANCHOR = "M791.25,531.93a16.64"
MASCOT_LEN = 513
MASCOT_PATCH = [
    (45, " "), (102, " "), (142, " "), (240, " "), (297, " "),
    (352, ","), (406, " "), (447, ","), (464, " "),
]
MASCOT_TAIL = "531.93Z"  # end marker of the path, unchanged by the patch


def main(path: str) -> None:
    with open(path, encoding="utf-8") as fh:
        text = fh.read()

    applied = 0
    for old, new in FIXES:
        if new in text:
            continue  # already part of this snapshot
        count = text.count(old)
        if count != 1:
            sys.exit(
                f"design sync fixes: expected exactly 1 match for {old[:48]!r}, found {count}"
            )
        text = text.replace(old, new, 1)
        applied += 1

    # fix 4: mascot path separators (anchor + offset patch, see above)
    count = text.count(MASCOT_ANCHOR)
    if count != 1:
        sys.exit(f"design sync fixes: expected exactly 1 mascot path anchor, found {count}")
    start = text.index(MASCOT_ANCHOR)
    seg = text[start:start + MASCOT_LEN]
    if not seg.endswith(MASCOT_TAIL):
        sys.exit("design sync fixes: mascot path does not end where expected")
    is_new = all(seg[off] == ch for off, ch in MASCOT_PATCH)
    is_old = all(
        seg[off] == {" ": ",", ",": " "}[ch] for off, ch in MASCOT_PATCH
    )
    if not is_new:
        if not is_old:
            sys.exit(
                "design sync fixes: mascot path separators in unexpected state"
            )
        chars = list(seg)
        for off, new in MASCOT_PATCH:
            chars[off] = new
        text = text[:start] + "".join(chars) + text[start + MASCOT_LEN:]
        applied += 1

    with open(path, "w", encoding="utf-8") as fh:
        fh.write(text)
    print(f"design sync fixes applied: {applied}/{len(FIXES) + 1}")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "app/src/main/assets/index.html")
