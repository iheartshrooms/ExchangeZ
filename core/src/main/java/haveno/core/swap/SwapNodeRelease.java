/*
 * This file is part of Haveno.
 *
 * Haveno is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Haveno is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Haveno. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.core.swap;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import lombok.Value;

/**
 * ExchangeZ: the Bitcoin Core and Litecoin Core releases the app downloads to run a swap coin's
 * node for the user, one file per system, each with the SHA-256 hash from the release's signed
 * SHA256SUMS file. The hashes are built into the app, so a changed or bad download is refused.
 *
 * Bitcoin Core 31.1: SHA256SUMS from bitcoincore.org, signed by 11 of Bitcoin Core's builders
 * (keys from bitcoin-core/guix.sigs). Litecoin Core 0.21.5.8: SHA256SUMS.asc from
 * download.litecoin.org, signed with Litecoin's release key D35621D5 3A1CC6A3 456758D0 3620E9D3
 * 87E55666.
 */
public final class SwapNodeRelease {

    @Value
    public static class File {
        String system;       // the system it runs on, as system() names it
        String path;         // where to download it, under the release's address
        String sha256;
        String program;      // the node program inside the archive
    }

    @Value
    public static class Release {
        SwapCoin coin;
        String version;
        String baseUrl;
        String programName;  // the node program's name, e.g. bitcoind
        List<File> files;

        public Optional<File> forSystem(String system) {
            return files.stream().filter(file -> file.getSystem().equals(system)).findFirst();
        }

        public String getHost() {
            return baseUrl.replaceFirst("^https://", "").replaceFirst("/.*$", "");
        }
    }

    public static final Release BITCOIN = new Release(SwapCoin.BTC, "31.1", "https://bitcoincore.org/bin/bitcoin-core-31.1/", "bitcoind", List.of(
            new File("windows-x64", "bitcoin-31.1-win64.zip", "c99ef173471c58e6766d9eebd12e6c35349082eeed3939bc99eed58ef57db587",
                    "bitcoin-31.1/bin/bitcoind.exe"),
            new File("mac-arm64", "bitcoin-31.1-arm64-apple-darwin.tar.gz", "16a097c09fbd7eb78b240ce1dae123663ea2e5e377cfd6a951e71e227e23cf2f",
                    "bitcoin-31.1/bin/bitcoind"),
            new File("mac-x64", "bitcoin-31.1-x86_64-apple-darwin.tar.gz", "bc506958d0f387c1ea770bdc7c7192a505fa645ff62cabcc7761fa7eb89e867e",
                    "bitcoin-31.1/bin/bitcoind"),
            new File("linux-x64", "bitcoin-31.1-x86_64-linux-gnu.tar.gz", "b80d9c3e04da78fb6f0569685673418cf686fadba9042d926d13fb87ff503f9e",
                    "bitcoin-31.1/bin/bitcoind"),
            new File("linux-arm64", "bitcoin-31.1-aarch64-linux-gnu.tar.gz", "dcf1873f2208ba4f962f3398d47e154c39c0084be8f4553e05c940d0ace3d004",
                    "bitcoin-31.1/bin/bitcoind")));

    public static final Release LITECOIN = new Release(SwapCoin.LTC, "0.21.5.8", "https://download.litecoin.org/litecoin-0.21.5.8/", "litecoind", List.of(
            new File("windows-x64", "win/litecoin-0.21.5.8-win64.zip", "78593091ef3545a2f06335d5f9ac5137a59e258d17e978951db693083b294109",
                    "litecoin-0.21.5.8/bin/litecoind.exe"),
            // Litecoin Core has no build for Apple silicon; its Intel build runs there through Rosetta
            new File("mac-arm64", "osx/litecoin-0.21.5.8-osx64.tar.gz", "32fda6b90dba7103073486e63d01c39c7586ceabe0ce06672e756e3be957be3b",
                    "litecoin-0.21.5.8/bin/litecoind"),
            new File("mac-x64", "osx/litecoin-0.21.5.8-osx64.tar.gz", "32fda6b90dba7103073486e63d01c39c7586ceabe0ce06672e756e3be957be3b",
                    "litecoin-0.21.5.8/bin/litecoind"),
            new File("linux-x64", "linux/litecoin-0.21.5.8-x86_64-linux-gnu.tar.gz", "43200c9f9d65ebc126ea5833ca9429e144c4b3273da6bb9f4e89fd7450ab1be9",
                    "litecoin-0.21.5.8/bin/litecoind"),
            new File("linux-arm64", "linux/litecoin-0.21.5.8-aarch64-linux-gnu.tar.gz", "129f55defb9045d5635566382c7b9f6fd227d4106a6fc07847a38b25ff9b29a1",
                    "litecoin-0.21.5.8/bin/litecoind")));

    private SwapNodeRelease() {
    }

    public static Release of(SwapCoin coin) {
        return coin == SwapCoin.BTC ? BITCOIN : LITECOIN;
    }

    /**
     * This computer's system, as the release files name it: windows-x64, mac-arm64, mac-x64,
     * linux-x64 or linux-arm64; anything else has no file.
     */
    public static String system() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String cpu = arch.equals("aarch64") || arch.equals("arm64") ? "arm64" : arch.equals("amd64") || arch.equals("x86_64") ? "x64" : arch;
        if (os.startsWith("windows")) return "windows-" + cpu;
        if (os.contains("mac")) return "mac-" + cpu;
        return "linux-" + cpu;
    }
}
