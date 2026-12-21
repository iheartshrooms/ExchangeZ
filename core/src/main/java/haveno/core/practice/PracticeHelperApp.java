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

package haveno.core.practice;

import haveno.common.config.Config;
import haveno.core.btcz.BtczManagedNode;
import haveno.core.btcz.rpc.BtczRpcClient;
import haveno.proto.grpc.GetVersionGrpc;
import haveno.proto.grpc.GetVersionRequest;
import haveno.proto.grpc.ShutdownServerGrpc;
import haveno.proto.grpc.StopRequest;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.stub.AbstractStub;
import io.grpc.stub.MetadataUtils;
import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * ExchangeZ: one of practice mode's helper apps (the robot arbitrator or a robot trader): the
 * ExchangeZ daemon, run as its own program from the app's own files, with its own BitcoinZ node
 * on the practice network. The practice network drives it through the daemon's API, which
 * answers only on this computer, with a random password.
 */
@Slf4j
public class PracticeHelperApp {

    private static final long WAIT_FOR_API_MS = TimeUnit.MINUTES.toMillis(5);

    @Getter
    private final String name;
    private final File dir;
    private final int nodePort;
    private final int apiPort;
    private final int btczRpcPort;
    @Nullable
    private BtczManagedNode btczNode;
    @Getter
    @Nullable
    private BtczRpcClient btczRpc;
    @Nullable
    private Process process;
    @Nullable
    private ManagedChannel channel;
    private String apiPassword;

    public PracticeHelperApp(String name, File dir, int nodePort, int apiPort, int btczRpcPort) {
        this.name = name;
        this.dir = dir;
        this.nodePort = nodePort;
        this.apiPort = apiPort;
        this.btczRpcPort = btczRpcPort;
    }

    public File getDir() {
        return dir;
    }

    /**
     * Starts the helper's BitcoinZ node and the helper app, and waits until its API answers.
     */
    public void start(File binary, List<String> commonArgs) throws IOException, InterruptedException {
        Files.createDirectories(dir.toPath());
        btczNode = new BtczManagedNode(binary, new File(dir, "bitcoinz"), BtczManagedNode.getDefaultParamsDir(), Config.BTCZ_REGTEST, 0,
                List.of("connect=127.0.0.1:" + Config.PRACTICE_NETWORK_P2P_PORT), btczRpcPort);
        btczRpc = new BtczRpcClient(btczNode.prepareConfig().withNodeName("practice " + name + " BitcoinZ"));
        btczNode.startInBackground();
        apiPassword = readOrMakePassword(new File(dir, "api-password"));

        List<String> args = new ArrayList<>(commonArgs);
        args.add("--nodePort=" + nodePort);
        args.add("--appDataDir=" + new File(dir, "app").getAbsolutePath());
        args.add("--apiPort=" + apiPort);
        args.add("--apiPassword=" + apiPassword);
        args.add("--passwordRequired=false");
        args.add("--btczRunNode=false");
        args.add("--btczNodePort=" + btczRpcPort);
        args.add("--btczNodeUsername=" + BtczManagedNode.RPC_USER);
        args.add("--btczNodePassword=" + btczRpc.getConfig().getPassword());
        process = startJavaProgram("haveno.daemon.app.HavenoDaemonMain", args, dir, "768m");
        channel = ManagedChannelBuilder.forAddress("127.0.0.1", apiPort).usePlaintext().build();

        long deadline = System.currentTimeMillis() + WAIT_FOR_API_MS;
        while (true) {
            try {
                withPassword(GetVersionGrpc.newBlockingStub(channel)).getVersion(GetVersionRequest.newBuilder().build());
                break;
            } catch (RuntimeException e) {
                if (!process.isAlive()) throw new IOException("The practice " + name + " stopped while starting; see its log in " + dir);
                if (System.currentTimeMillis() > deadline) throw new IOException("The practice " + name + " did not start");
                Thread.sleep(2000);
            }
        }
        log.info("Practice {} is up", name);
    }

    public ManagedChannel getChannel() {
        if (channel == null) throw new IllegalStateException("The practice " + name + " has not started");
        return channel;
    }

    /**
     * A stub of the helper's API that sends its password.
     */
    public <S extends AbstractStub<S>> S withPassword(S stub) {
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("password", Metadata.ASCII_STRING_MARSHALLER), apiPassword);
        return stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    private static String readOrMakePassword(File file) throws IOException {
        if (file.isFile()) return Files.readString(file.toPath(), StandardCharsets.UTF_8).trim();
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        String password = HexFormat.of().formatHex(bytes);
        Files.writeString(file.toPath(), password, StandardCharsets.UTF_8);
        return password;
    }

    /**
     * Runs a part of ExchangeZ as its own Java program, from the app's own files and Java, with
     * the given heap size. Its output goes to output.log in the given folder.
     */
    static Process startJavaProgram(String mainClass, List<String> args, File dir, String maxHeap) throws IOException {
        Files.createDirectories(dir.toPath());
        List<String> command = new ArrayList<>();
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        command.add(new File(new File(System.getProperty("java.home"), "bin"), windows ? "java.exe" : "java").getAbsolutePath());
        for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            // the app's own memory settings and launcher details are not the helper's
            if (arg.startsWith("-Djpackage") || arg.startsWith("-agentlib") || arg.startsWith("-javaagent") || arg.startsWith("-Xdebug")
                    || arg.startsWith("-Xmx") || arg.startsWith("-Xms") || arg.startsWith("-XX:MaxRAM")) continue;
            command.add(arg);
        }
        command.add("-Xmx" + maxHeap);
        command.add("-Djava.awt.headless=true");
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(mainClass);
        command.addAll(args);
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(new File(dir, "output.log")));
        return builder.start();
    }

    /**
     * Asks the helper app to shut down, then stops its BitcoinZ node.
     */
    public void stop() {
        if (process != null && process.isAlive() && channel != null) {
            try {
                withPassword(ShutdownServerGrpc.newBlockingStub(channel)).withDeadlineAfter(10, TimeUnit.SECONDS).stop(StopRequest.newBuilder().build());
            } catch (RuntimeException e) {
                log.info("Practice {} did not take the stop request: {}", name, e.getMessage());
            }
            try {
                if (!process.waitFor(30, TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (channel != null) channel.shutdownNow();
        if (btczNode != null) btczNode.stop();
    }
}
