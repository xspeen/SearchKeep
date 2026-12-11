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
    # 4: wheat mascot final path — arc-parameter separators normalised
    (
        "'M791.25,531.93a16.64,16.64 0,0 0,-5.5 0,14.16,14.16,0 0,0 -5.2,1.92 11.44,11.44,0 0,0 -3.59 3.54,20.23,20.23,0 0,0 -5.09,-4.41 15.39,15.39 0,0,0,-6.87 -2.25,14 14,0 0,0 -7.09,1.18A10.61,10.61 0,0 0,753 537a10.75,10.75 0,0 1,5.06 -4.78,13.86,13.86,0 0,1 6.89,-0.94 15.72,15.72 0,0,1 6.57 2.27,19.43,19.43,0 0,1 5.18,4.67 0.4,0.4 0,0 0,0.12 0.1,0.38 0.38 0 0,0 0.51,-0.15h0a10.67,10.67 0,0 1,3.59 -3.73,13.53,13.53,0 0,1 4.93,-1.86 20.16,20.16,0 0,1 5.32 -0.17,13.76,13.76,0 0,1 5.13,1.56A12,12 0,0 0,791.25 531.93Z",
        "'M791.25,531.93a16.64,16.64 0,0 0,-5.5 0,14.16 14.16,0 0,0 -5.2,1.92 11.44 11.44,0 0,0 -3.59 3.54,20.23 20.23,0 0,0 -5.09,-4.41 15.39 15.39,0 0,0 -6.87 -2.25,14 14,0 0,0 -7.09,1.18A10.61,10.61 0,0 0,753 537a10.75,10.75 0,0 1,5.06 -4.78,13.86 13.86,0 0,1 6.89,-0.94 15.72 15.72,0 0,1 6.57 2.27,19.43 19.43,0 0,1 5.18,4.67 0.4,0.4 0,0 0,0.12 0.1,0.38 0.38,0 0,0 0.51,-0.15h0a10.67,10.67 0,0 1,3.59 -3.73,13.53 13.53,0 0,1 4.93,-1.86 20.16 20.16,0 0,1 5.32 -0.17,13.76 13.76,0 0,1 5.13,1.56A12,12 0,0 0,791.25 531.93Z",
    ),
]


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
                f"design_sync_fixes: expected exactly 1 match for {old[:48]!r}, found {count}"
            )
        text = text.replace(old, new, 1)
        applied += 1

    with open(path, "w", encoding="utf-8") as fh:
        fh.write(text)
    print(f"design sync fixes applied: {applied}/{len(FIXES)}")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "app/src/main/assets/index.html")
