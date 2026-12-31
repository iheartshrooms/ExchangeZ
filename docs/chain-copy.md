# The BitcoinZ chain copy

A new ExchangeZ app downloads a copy of the BitcoinZ chain (a `bootstrap.dat` file, in parts) for its node's first start, instead of syncing every block from BitcoinZ's few peers. The node imports it and checks every block itself, as it does blocks from peers. Each part's SHA-256 hash is written in the app (`core/src/main/java/haveno/core/btcz/BtczBootstrap.java`), so a broken or swapped part is refused before it wastes the import.

The copy is:

1. the DADzCore copy (github.com/DADzCore/bitcoinz-bootstrap-march-2026, April 2026 release), up to the block of 2 April 2026, then
2. ExchangeZ's own additions: the blocks after it, each addition a release of this repository with the tag `chain-<last block's height>`. The first, `chain-1899867`, holds blocks 1,744,881 to 1,899,867 (31 December 2026).

A `bootstrap.dat` is just blocks one after another, so the parts of all of them join into one file.

## Making an addition (every few months)

1. In ExchangeZ, with its BitcoinZ node synced, press **Ctrl+B**. The window shows which blocks an addition would hold: from the copy's end to the node's height, less the newest 100 blocks.
   - The node must still have those blocks. A node that keeps all blocks always does. The app's pruned node (Settings → Network info) keeps about 2 GB of the newest blocks, which is months of BitcoinZ blocks, so it does too if additions are made regularly.
   - The node must run on the same computer, since it writes the file itself.
2. Choose a folder with about twice the addition's size free, and click **Make the addition**. The node writes the blocks (its `dumpbootstrap` command). The app checks them (every block in order, and the last one the node's block at that height), cuts them into parts of at most 1 GiB, and writes `SHA256SUMS.txt` and `chain-copy-info.txt`.
3. On GitHub, open **Releases → Draft a new release**.
   - Tag: the one the window gives, `chain-<height>`. The app's update check only looks at version tags like `v0.2.1`, so this release is never offered as an update.
   - Title: e.g. "BitcoinZ chain copy to block <height>".
   - Tick **Set as a pre-release**, and untick **Set as the latest release**.
   - Attach the parts and `SHA256SUMS.txt`, then publish.
4. Give `chain-copy-info.txt` to whoever prepares the next ExchangeZ version. It has the `Part` lines to add after the last part in `BtczBootstrap.PARTS` (each with the height of its first whole block), and the new `LAST_BLOCK_HASH` and `LAST_HEIGHT`. It holds no secrets. From that version on, new apps download the addition too, and so do apps whose node has fallen far behind (see below).

Anyone with a BitcoinZ node can check an addition: `bitcoinz-cli dumpbootstrap <file> <last height> <first height>` writes the same blocks, so the same SHA-256 hashes.

## Nodes that fell far behind

The app notes its node's height while it runs. At a later start, if the copy ends at least 20,000 blocks (about five weeks) past that height, it downloads only the parts from the one holding the node's next block, puts them where the node imports them, and keeps all blocks until the node has synced again (as for a first start). The node skips the blocks it already has and checks every new one. This only helps when the copy is newer than the node, so it relies on additions being made every few months.

## Releases of older versions

An older app keeps downloading the parts it lists, so published parts must never be changed or deleted. Additions only ever add parts.
