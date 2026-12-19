# Instructions for coding agents

1. Read [SPEC.md](SPEC.md) (what to build) and [PLAN.md](PLAN.md) (order and proof) in full before writing code.
2. Follow the owner's pixel-apk skill for pins, signing, CI and Obtainium delivery. Its canonical copy is in the
   repository `DKurocl/pixel-apk` under `.agents/skills/pixel-apk/`; this repository keeps a copy at the same path.
   Where the skill and SPEC.md disagree on build or delivery, the skill wins; on product and design, SPEC.md wins.
3. Look and motion follow `docs/FAMILY-STYLE.md`. Build every phone screen from the `:family` kit; never write a
   second version of a part. If a part is missing, add it to the kit first (and tell the owner), then use it. Every
   screen goes into the gallery test; look at the gallery CI publishes before reporting done.
4. This repository (DKurocl/pc) holds PC: the phone app in `apps/pc` and PC Agent, its Windows side, in `agent`
   (Rust). The two share `protocol/fixtures`; change both sides and the fixtures together. Library is a different
   app in DKurocl/library: never put Library code here.
5. The owner's phone is a Pixel 10 Pro XL on the newest Android; the PC runs Windows 11 x64. No fallbacks for older
   systems. PC Agent is not released: build it and install it on the owner's PC by hand when asked.
6. Build the agent with `CARGO_TARGET_DIR` outside the repository when its path is long (Windows' 260-character
   limit breaks build scripts otherwise).
7. Reply to the owner in Ukrainian, short. App UI is English. Never write U+2013 or U+2014 anywhere.
8. Commits are authored by the owner's identity configured in the environment; do not add other identities.
9. Never claim a check passed unless CI, an emulator or a device run shows it. Never fabricate goldens, baseline
   profiles, measurements or screenshots. Report what was not run.
10. Ship complete features only: no placeholders, no TODOs, no partial screens. If something in SPEC.md cannot be
    built, stop and say why instead of shipping a stub.

For Pixel APK tasks, read .agents/skills/pixel-apk/SKILL.md. Run check_family.py and check_design.py --release on
the repository root before a release.
