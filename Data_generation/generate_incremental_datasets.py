#!/usr/bin/env python3
"""Stream a CSV into origin/insert/delete/final experimental datasets."""
import argparse
import csv
import json
import random
import shutil
import sys
import uuid
from contextlib import ExitStack
from decimal import Decimal, InvalidOperation, ROUND_FLOOR
from pathlib import Path


def records(path, encoding, delimiter, has_header):
    with path.open('r', encoding=encoding, newline='') as stream:
        reader = csv.reader(stream, delimiter=delimiter)
        header = next(reader, None) if has_header else None
        yield header
        for row in reader:
            # Ignore physically empty lines, not records containing empty fields.
            if row:
                yield row


def generate(args):
    source = args.input.resolve()
    mode = {'插入': 'insert', '删除': 'delete', '混合': 'mixed'}.get(args.mode, args.mode)
    try:
        percent = Decimal(args.ratio.rstrip('%'))
    except InvalidOperation:
        raise ValueError('ratio must be a percentage number, e.g. 10 or 10%')
    if not percent.is_finite() or not 0 <= percent <= 100:
        raise ValueError('ratio must be between 0 and 100 percent')
    if len(args.delimiter) != 1:
        raise ValueError('delimiter must be one character')
    # Permit long text fields without truncation.
    limit = sys.maxsize
    while True:
        try:
            csv.field_size_limit(limit)
            break
        except OverflowError:
            limit //= 10
    before = source.stat()
    rows = records(source, args.encoding, args.delimiter, not args.no_header)
    header = next(rows)
    if not args.no_header and header is None:
        raise ValueError('Input is empty; no header found')
    n = sum(1 for _ in rows)
    r = percent / 100
    # floor(N*a/(1+a)) ensures increment/origin does not exceed requested ratio.
    a = r / 2 if mode == 'mixed' else r
    inserted = 0 if mode == 'delete' else int((Decimal(n) * a / (1 + a)).to_integral_value(rounding=ROUND_FLOOR))
    origin = n - inserted
    deleted = inserted if mode == 'mixed' else (int((Decimal(n) * r).to_integral_value(rounding=ROUND_FLOOR)) if mode == 'delete' else 0)
    counts = {'origin': origin, 'final': origin - deleted + inserted}
    if mode in ('insert', 'mixed'):
        counts['insert'] = inserted
    if mode in ('delete', 'mixed'):
        counts['delete'] = deleted
    output = args.output.resolve()
    if output.exists():
        raise ValueError('Output directory already exists; choose a new directory to avoid overwriting results')
    output.parent.mkdir(parents=True, exist_ok=True)
    staging = output.parent / ('.csv-split-' + uuid.uuid4().hex)
    staging.mkdir()
    rng = random.Random(args.seed)
    written = dict.fromkeys(counts, 0)
    try:
        with ExitStack() as stack:
            writers = {}
            for kind in counts:
                stream = stack.enter_context((staging / (source.stem + '_' + kind + '.csv')).open('w', encoding=args.encoding, newline=''))
                writers[kind] = csv.writer(stream, delimiter=args.delimiter)
                if header is not None:
                    writers[kind].writerow(header)

            def emit(kind, row):
                writers[kind].writerow(row)
                written[kind] += 1

            remaining, insert_left = n, inserted
            origin_left, delete_left = origin, deleted
            rows = records(source, args.encoding, args.delimiter, not args.no_header)
            if next(rows) != header:
                raise ValueError('Input header changed between passes')
            for row in rows:
                if remaining <= 0:
                    raise ValueError('Input changed between passes')
                take_insert = insert_left > 0 and rng.randrange(remaining) < insert_left
                remaining -= 1
                if take_insert:
                    insert_left -= 1
                    emit('insert', row)
                    emit('final', row)
                else:
                    emit('origin', row)
                    take_delete = delete_left > 0 and rng.randrange(origin_left) < delete_left
                    origin_left -= 1
                    if take_delete:
                        delete_left -= 1
                        emit('delete', row)
                    else:
                        emit('final', row)
            after = source.stat()
            if remaining or written != counts or (before.st_size, before.st_mtime_ns) != (after.st_size, after.st_mtime_ns):
                raise ValueError('Input changed between passes or row counts do not match')
        report = {
            'input': str(source), 'mode': mode, 'requested_percent': str(percent),
            'seed': args.seed, 'input_rows': n, 'counts': counts,
            'actual_insert_percent': 100 * inserted / origin if origin else None,
            'actual_delete_percent': 100 * deleted / origin if origin else None,
            'actual_total_percent': 100 * (inserted + deleted) / origin if origin else None,
            'note': 'Header excluded; empty physical lines ignored; no deduplication. Final preserves input row order.'
        }
        (staging / 'summary.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
        staging.rename(output)
        print(json.dumps(report, ensure_ascii=False, indent=2))
        print('Output:', output)
    finally:
        if staging.exists():
            shutil.rmtree(staging)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('input', type=Path, help='Input CSV')
    parser.add_argument('--ratio', required=True, help='Percentage (0..100), e.g. 10')
    parser.add_argument('--mode', required=True, choices=['insert', 'delete', 'mixed', '插入', '删除', '混合'])
    parser.add_argument('--output', required=True, type=Path, help='New output directory')
    parser.add_argument('--seed', type=int, default=None, help='Optional reproducible random seed')
    parser.add_argument('--encoding', default='utf-8-sig', help='Input/output encoding (default utf-8-sig)')
    parser.add_argument('--delimiter', default=',')
    parser.add_argument('--no-header', action='store_true', help='Treat first record as data')
    args = parser.parse_args()
    try:
        generate(args)
    except (ValueError, OSError, csv.Error) as exc:
        parser.exit(1, 'Error: ' + str(exc) + '\n')


if __name__ == '__main__':
    main()
