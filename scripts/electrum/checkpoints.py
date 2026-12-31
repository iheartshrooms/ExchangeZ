#!/usr/bin/env python3
"""ExchangeZ: adds newer checkpoints to core/src/main/resources/electrum-checkpoints.txt.

Traders on public servers check Bitcoin and Litecoin block headers themselves, starting from the
newest checkpoint in that file. This script picks, for each coin, the newest difficulty-period start
that is at least DEPTH blocks deep, asks two independent block explorers for its hash, and adds a
line only if both give the same hash. Nothing is changed if they disagree or can't be reached.

Usage: python3 scripts/electrum/checkpoints.py [path of electrum-checkpoints.txt]
"""

import datetime
import json
import re
import sys
import urllib.request

DEPTH = 1000  # about a week of Bitcoin blocks, so the block is settled
FILE = "core/src/main/resources/electrum-checkpoints.txt"

# per coin: how heights line up with difficulty periods, and two explorers (tip height url, hash url)
COINS = {
    "BTC": {
        "offset": 0,  # Bitcoin's checkpoints are multiples of 2016
        "explorers": [
            ("mempool.space", "https://mempool.space/api/blocks/tip/height", "https://mempool.space/api/block-height/{}"),
            ("blockstream.info", "https://blockstream.info/api/blocks/tip/height", "https://blockstream.info/api/block-height/{}"),
        ],
    },
    "LTC": {
        "offset": 1,  # Litecoin's are one less (2016 * n - 1)
        "explorers": [
            ("litecoinspace.org", "https://litecoinspace.org/api/blocks/tip/height", "https://litecoinspace.org/api/block-height/{}"),
            ("blockcypher.com", "https://api.blockcypher.com/v1/ltc/main", "https://api.blockcypher.com/v1/ltc/main/blocks/{}"),
        ],
    },
}


def fetch(url):
    request = urllib.request.Request(url, headers={"User-Agent": "ExchangeZ-checkpoints"})
    with urllib.request.urlopen(request, timeout=30) as response:
        return response.read().decode().strip()


def tip(url):
    text = fetch(url)
    return int(json.loads(text)["height"]) if text.startswith("{") else int(text)


def block_hash(url):
    text = fetch(url)
    value = json.loads(text)["hash"] if text.startswith("{") else text
    if not re.fullmatch(r"[0-9a-f]{64}", value):
        raise ValueError("not a block hash: " + value[:80])
    return value


def newest_in_file(lines, coin):
    heights = [int(parts[2]) for parts in (line.split() for line in lines)
               if len(parts) == 4 and parts[0] == coin and parts[1] == "main"]
    return max(heights, default=-1)


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else FILE
    with open(path, encoding="utf-8") as f:
        lines = f.read().splitlines()
    added = []
    for coin, info in COINS.items():
        explorers = info["explorers"]
        try:
            height = min(tip(explorer[1]) for explorer in explorers) - DEPTH
            height = (height + info["offset"]) // 2016 * 2016 - info["offset"]
            if height <= newest_in_file(lines, coin):
                print(f"{coin}: the newest checkpoint ({newest_in_file(lines, coin)}) is already the newest settled one")
                continue
            hashes = {name: block_hash(url.format(height)) for name, _, url in explorers}
        except Exception as e:  # noqa: BLE001 - any failure means no change for this coin
            print(f"{coin}: not changed, an explorer couldn't be reached: {e}")
            continue
        if len(set(hashes.values())) != 1:
            print(f"{coin}: not changed, the explorers disagree about block {height}: {hashes}")
            continue
        value = next(iter(hashes.values()))
        names = " and ".join(hashes)
        added.append(f"# Added on {datetime.date.today():%d %B %Y}: the hash both {names} gave for {coin} block {height}.")
        added.append(f"{coin} main {height} {value}")
        print(f"{coin}: block {height} {value} ({names} agree)")
    if added:
        with open(path, "a", encoding="utf-8") as f:
            f.write("\n".join(added) + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
