# producer-out

Measurement output, not source. Each file is the producer's own timeline as the
emulator printed it, written by `.github/workflows/measure-producer.yml` on a push
to `instinct/producer-latency`; the workflow replaces the same path every run and
never appends. Do not edit these files by hand: a number here is only true for the
commit named on its first line. Files published before 2026-12-23 carry no such
line, so they say nothing about which commit they measured.
