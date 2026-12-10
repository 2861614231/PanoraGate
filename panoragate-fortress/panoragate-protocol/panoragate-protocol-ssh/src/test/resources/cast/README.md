# VT Replay Fixtures

The checked-in top/vim/tmux streams are synthetic, sanitized reproductions of
alternate-screen redraw operations. No production session text, hostname,
address, credential or recording identifier is copied into these fixtures.
They assert cursor placement, erase and scrolling behavior, not real-session
visual parity. Real recordings stay in the ignored repository recordings/
directory and are replayed locally with -Dvt.recordings=<absolute directory>.
The test emits counts only and never prints recording contents.
Real-session visual acceptance uses VtTuiIntegrationTest with vt.tui.capture and
devtools/fortress/audit-hook/verify-player.mjs. On 2026-10-14, fresh controlled
top/vim/tmux SSH captures matched asciinema-player 3.17.0 at each screen row,
including 80x24 to 100x30 resize and forward/backward seek. Captures, expected
snapshots and inspected screenshots remain in .local/scratch/vt-tui; the
synthetic fixtures above are kept distinct from that acceptance evidence.
