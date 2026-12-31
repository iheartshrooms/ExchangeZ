package haveno.common.config;

import ch.qos.logback.classic.Level;
import joptsimple.AbstractOptionSpec;
import joptsimple.ArgumentAcceptingOptionSpec;
import joptsimple.HelpFormatter;
import joptsimple.OptionException;
import joptsimple.OptionParser;
import joptsimple.OptionSet;
import joptsimple.OptionSpec;
import joptsimple.OptionSpecBuilder;
import joptsimple.util.PathConverter;
import joptsimple.util.PathProperties;
import joptsimple.util.RegexMatcher;
import org.bitcoinj.core.NetworkParameters;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static com.google.common.base.Preconditions.checkNotNull;
import static java.lang.String.format;
import static java.util.stream.Collectors.toList;

/**
 * Parses and provides access to all Haveno configuration options specified at the command
 * line and/or via the {@value DEFAULT_CONFIG_FILE_NAME} config file, including any
 * default values. Constructing a {@link Config} instance is generally side-effect free,
 * with one key exception being that {@value APP_DATA_DIR} and its subdirectories will
 * be created if they do not already exist. Care is taken to avoid inadvertent creation or
 * modification of the actual system user data directory and/or the production Haveno
 * application data directory. Calling code must explicitly specify these values; they are
 * never assumed.
 * <p/>
 * Note that this class deviates from typical JavaBean conventions in that fields
 * representing configuration options are public and have no corresponding accessor
 * ("getter") method. This is because all such fields are final and therefore not subject
 * to modification by calling code and because eliminating the accessor methods means
 * eliminating hundreds of lines of boilerplate code and one less touchpoint to deal with
 * when adding or modifying options. Furthermore, while accessor methods are often useful
 * when mocking an object in a testing context, this class is designed for testability
 * without needing to be mocked. See {@code ConfigTests} for examples.
 * @see #Config(String...)
 * @see #Config(String, File, String...)
 */
public class Config {

    // Option name constants
    public static final String HELP = "help";
    public static final String APP_NAME = "appName";
    public static final String USER_DATA_DIR = "userDataDir";
    public static final String APP_DATA_DIR = "appDataDir";
    public static final String CONFIG_FILE = "configFile";
    public static final String MAX_MEMORY = "maxMemory";
    public static final String DUMP_HEAP_ON_OUT_OF_MEMORY_ERROR = "dumpHeapOnOutOfMemoryError";
    public static final String LOG_LEVEL = "logLevel";
    public static final String BANNED_XMR_NODES = "bannedXmrNodes";
    public static final String BANNED_PRICE_RELAY_NODES = "bannedPriceRelayNodes";
    public static final String BANNED_SEED_NODES = "bannedSeedNodes";
    public static final String BASE_CURRENCY_NETWORK = "baseCurrencyNetwork";
    public static final String REFERRAL_ID = "referralId";
    public static final String USE_DEV_MODE = "useDevMode";
    public static final String USE_DEV_MODE_HEADER = "useDevModeHeader";
    public static final String TOR_DIR = "torDir";
    public static final String STORAGE_DIR = "storageDir";
    public static final String KEY_STORAGE_DIR = "keyStorageDir";
    public static final String WALLET_DIR = "walletDir";
    public static final String WALLET_RPC_BIND_PORT = "walletRpcBindPort";
    public static final String USE_DEV_PRIVILEGE_KEYS = "useDevPrivilegeKeys";
    public static final String DUMP_STATISTICS = "dumpStatistics";
    public static final String IGNORE_DEV_MSG = "ignoreDevMsg";
    public static final String PROVIDERS = "providers";
    public static final String SEED_NODES = "seedNodes";
    public static final String BAN_LIST = "banList";
    public static final String NODE_PORT = "nodePort";
    public static final String HIDDEN_SERVICE_ADDRESS = "hiddenServiceAddress";
    public static final String HIDDEN_SERVICE_KEY_FILE = "hiddenServiceKeyFile";
    public static final String USE_LOCALHOST_FOR_P2P = "useLocalhostForP2P";
    public static final String MAX_CONNECTIONS = "maxConnections";
    public static final String ENVELOPE_LIMITS_GLOBAL_DEFAULT = "envelopeLimitsGlobalDefault";
    public static final String ENVELOPE_LIMITS_GLOBAL_UNKNOWN_PEERS = "envelopeLimitsGlobalUnknownPeers";
    public static final String ENVELOPE_LIMITS_GLOBAL_OVERRIDES = "envelopeLimitsGlobalOverrides";
    public static final String ENVELOPE_LIMITS_CONNECTION_DEFAULT = "envelopeLimitsConnectionDefault";
    public static final String ENVELOPE_LIMITS_CONNECTION_OVERRIDES = "envelopeLimitsConnectionOverrides";
    public static final String SOCKS_5_PROXY_XMR_ADDRESS = "socks5ProxyXmrAddress";
    public static final String SOCKS_5_PROXY_HTTP_ADDRESS = "socks5ProxyHttpAddress";
    public static final String USE_TOR_FOR_XMR = "useTorForXmr";
    public static final String TORRC_FILE = "torrcFile";
    public static final String TORRC_OPTIONS = "torrcOptions";
    public static final String HIDDEN_SERVICE_FLAGS = "hiddenServiceFlags";
    public static final String HIDDEN_SERVICE_PARAMS = "hiddenServiceParams";
    public static final String TOR_CONTROL_HOST = "torControlHost";
    public static final String TOR_CONTROL_PORT = "torControlPort";
    public static final String TOR_CONTROL_PASSWORD = "torControlPassword";
    public static final String TOR_CONTROL_COOKIE_FILE = "torControlCookieFile";
    public static final String TOR_CONTROL_USE_SAFE_COOKIE_AUTH = "torControlUseSafeCookieAuth";
    public static final String TOR_STREAM_ISOLATION = "torStreamIsolation";
    public static final String MSG_THROTTLE_PER_SEC = "msgThrottlePerSec";
    public static final String MSG_THROTTLE_PER_10_SEC = "msgThrottlePer10Sec";
    public static final String SEND_MSG_THROTTLE_TRIGGER = "sendMsgThrottleTrigger";
    public static final String SEND_MSG_THROTTLE_SLEEP = "sendMsgThrottleSleep";
    public static final String IGNORE_LOCAL_XMR_NODE = "ignoreLocalXmrNode";
    public static final String BITCOIN_REGTEST_HOST = "bitcoinRegtestHost";
    public static final String XMR_NODE = "xmrNode";
    public static final String XMR_NODE_USERNAME = "xmrNodeUsername";
    public static final String XMR_NODE_PASSWORD = "xmrNodePassword";
    public static final String XMR_NODES = "xmrNodes";
    public static final String BTCZ_NODE_HOST = "btczNodeHost";
    public static final String BTCZ_NODE_PORT = "btczNodePort";
    public static final String BTCZ_NODE_USERNAME = "btczNodeUsername";
    public static final String BTCZ_NODE_PASSWORD = "btczNodePassword";
    public static final String BTCZ_RUN_NODE = "btczRunNode";
    public static final String BTCZ_NODE_BINARY = "btczNodeBinary";
    public static final String BTCZ_NODE_PRUNE = "btczNodePrune";
    public static final String BTCZ_NODE_BOOTSTRAP = "btczNodeBootstrap";
    public static final String BTCZ_NODE_ARGS = "btczNodeArgs";
    public static final String PRACTICE = "practice";

    // ExchangeZ: practice mode, a private BitcoinZ network on this computer with pretend coins
    public static final String PRACTICE_APP_NAME_SUFFIX = "-Practice";
    public static final int PRACTICE_NODE_PORT = 47100;
    public static final int PRACTICE_SEED_NODE_PORT = 47101;
    public static final int PRACTICE_ARBITRATOR_PORT = 47102; // the robot arbitrator's node port; its API is on 47122 and its BitcoinZ node on 47112
    public static final int PRACTICE_ROBOT_PORT = 47103; // the robot trader's node port; its API is on 47123 and its BitcoinZ node on 47113
    public static final int PRACTICE_ROBOT_2_PORT = 47104; // the second robot trader's, when practicing as the arbitrator: API 47124, BitcoinZ node 47114
    public static final int PRACTICE_PRICE_PORT = 47109;
    public static final int PRACTICE_NETWORK_RPC_PORT = 47110;
    public static final int PRACTICE_NETWORK_P2P_PORT = 47111;
    // the trader's stand-in Bitcoin and Litecoin nodes; the robot trader's are on the next port, the robot arbitrator's on the one after
    public static final int PRACTICE_BTC_NODE_PORT = 47130;
    public static final int PRACTICE_LTC_NODE_PORT = 47140;
    public static final String PRACTICE_SWAP_NODE_PASSWORD = "practice"; // the stand-ins answer only on this computer, with pretend coins
    // the practice float fund's Bitcoin and Litecoin addresses (practice chains only; nobody needs to spend from them)
    public static final String PRACTICE_BTC_FLOAT_FUND_ADDRESS = "bcrt1qtad28kknfgx3junfrwgdgrc7cwej3fp6gy5q3m";
    public static final String PRACTICE_LTC_FLOAT_FUND_ADDRESS = "rltc1qtad28kknfgx3junfrwgdgrc7cwej3fp6kfwfx9";
    // the practice float fund's address; its key is built into the app (PracticeNetwork), which is fine for pretend coins
    public static final String PRACTICE_FLOAT_FUND_ADDRESS = "tmCTvqe4iRf3agN6afRtSibmrr8cS5Mr5TM";
    public static final String BTCZ_NETWORK = "btczNetwork";
    public static final String BTCZ_FLOAT_FUND_ADDRESS = "btczFloatFundAddress";
    public static final String BTC_FLOAT_FUND_ADDRESS = "btcFloatFundAddress";
    public static final String LTC_FLOAT_FUND_ADDRESS = "ltcFloatFundAddress";
    public static final String BTC_NODE_HOST = "btcNodeHost";
    public static final String BTC_NODE_PORT = "btcNodePort";
    public static final String BTC_NODE_USERNAME = "btcNodeUsername";
    public static final String BTC_NODE_PASSWORD = "btcNodePassword";
    public static final String BTC_NODE_WALLET = "btcNodeWallet";
    public static final String BTC_RUN_NODE = "btcRunNode";
    public static final String START_MINIMIZED = "startMinimized";
    public static final String TRADE_ALERT_SERVICE_URL = "tradeAlertServiceUrl";
    // ExchangeZ: the alert service on the project website that sends Telegram and Discord trade alerts
    public static final String DEFAULT_TRADE_ALERT_SERVICE_URL = "https://iheartshrooms.com/exchangez-alerts/";
    public static final String BTC_NODE_BINARY = "btcNodeBinary";
    public static final String BTC_NODE_ARGS = "btcNodeArgs";
    public static final String LTC_NODE_HOST = "ltcNodeHost";
    public static final String LTC_NODE_PORT = "ltcNodePort";
    public static final String LTC_NODE_USERNAME = "ltcNodeUsername";
    public static final String LTC_NODE_PASSWORD = "ltcNodePassword";
    public static final String LTC_NODE_WALLET = "ltcNodeWallet";
    public static final String LTC_RUN_NODE = "ltcRunNode";
    public static final String LTC_NODE_BINARY = "ltcNodeBinary";
    public static final String LTC_NODE_ARGS = "ltcNodeArgs";
    public static final String BTC_SWAP_NODE = "btcSwapNode";
    public static final String LTC_SWAP_NODE = "ltcSwapNode";
    public static final String BTC_PUBLIC_SERVERS = "btcPublicServers";
    public static final String BTC_ELECTRUM_SERVERS = "btcElectrumServers";
    public static final String LTC_PUBLIC_SERVERS = "ltcPublicServers";
    public static final String LTC_ELECTRUM_SERVERS = "ltcElectrumServers";
    public static final String USE_NATIVE_XMR_WALLET = "useNativeXmrWallet";
    public static final String XMR_STREAM_ISOLATION = "xmrStreamIsolation";
    public static final String SOCKS5_DISCOVER_MODE = "socks5DiscoverMode";
    public static final String USE_ALL_PROVIDED_NODES = "useAllProvidedNodes";
    public static final String USER_AGENT = "userAgent";
    public static final String NUM_CONNECTIONS_FOR_BTC = "numConnectionsForBtc";
    public static final String API_PASSWORD = "apiPassword";
    public static final String API_PORT = "apiPort";
    public static final String API_BIND_ADDRESS = "apiBindAddress";
    public static final String API_HIDDEN_SERVICE = "apiHiddenService";
    public static final String API_HIDDEN_SERVICE_BEFORE_LOGIN = "apiHiddenServiceBeforeLogin";
    public static final String API_HIDDEN_SERVICE_PORT = "apiHiddenServicePort";
    public static final String PREVENT_PERIODIC_SHUTDOWN_AT_SEED_NODE = "preventPeriodicShutdownAtSeedNode";
    public static final String REPUBLISH_MAILBOX_ENTRIES = "republishMailboxEntries";
    public static final String LEGACY_FEE_DATAMAP = "dataMap";
    public static final String BTC_TX_FEE = "btcTxFee";
    public static final String BTC_MIN_TX_FEE = "btcMinTxFee";
    public static final String BTC_FEES_TS = "bitcoinFeesTs";
    public static final String BTC_FEE_INFO = "bitcoinFeeInfo";
    public static final String BYPASS_MEMPOOL_VALIDATION = "bypassMempoolValidation";
    public static final String PASSWORD_REQUIRED = "passwordRequired";
    public static final String UPDATE_XMR_BINARIES = "updateXmrBinaries";
    public static final String XMR_BLOCKCHAIN_PATH = "xmrBlockchainPath";
    public static final String DISABLE_RATE_LIMITS = "disableRateLimits";

    // Default values for certain options
    public static final int UNSPECIFIED_PORT = -1;
    public static final String DEFAULT_REGTEST_HOST = "none";
    public static final int DEFAULT_NUM_CONNECTIONS_FOR_BTC = 9; // down from BitcoinJ default of 12
    public static final String DEFAULT_BTCZ_NODE_HOST = "127.0.0.1";
    public static final int DEFAULT_BTCZ_MAINNET_RPC_PORT = 1979; // from src/chainparamsbase.cpp in btcz/bitcoinz
    public static final int DEFAULT_BTCZ_TESTNET_RPC_PORT = 11979; // also the regtest default
    public static final String BTCZ_MAINNET = "mainnet";
    public static final String BTCZ_TESTNET = "testnet";
    public static final String BTCZ_REGTEST = "regtest";
    static final String DEFAULT_CONFIG_FILE_NAME = "haveno.properties";

    // Static fields that provide access to Config properties in locations where injecting
    // a Config instance is not feasible. See Javadoc for corresponding static accessors.
    private static File APP_DATA_DIR_VALUE;
    private static BaseCurrencyNetwork BASE_CURRENCY_NETWORK_VALUE = BaseCurrencyNetwork.XMR_MAINNET;

    // Default "data dir properties", i.e. properties that can determine the location of
    // Haveno's application data directory (appDataDir)
    public final String defaultAppName;
    public final File defaultUserDataDir;
    public final File defaultAppDataDir;
    public final File defaultConfigFile;

    // Options supported only at the command-line interface (cli)
    public final boolean helpRequested;
    public final File configFile;

    public enum UseTorForXmr {
        AFTER_SYNC,
        OFF,
        ON
    }

    // Options supported on cmd line and in the config file
    public final String appName;
    public final File userDataDir;
    public final File appDataDir;
    public final int walletRpcBindPort;
    public final int nodePort;
    public final String  hiddenServiceAddress;
    public final File hiddenServiceKeyFile;
    public final int maxMemory;
    public final boolean dumpHeapOnOutOfMemoryError;
    public final String logLevel;
    public final List<String> bannedXmrNodes;
    public final List<String> bannedPriceRelayNodes;
    public final List<String> bannedSeedNodes;
    public final BaseCurrencyNetwork baseCurrencyNetwork;
    public final NetworkParameters networkParameters;
    public final boolean ignoreLocalXmrNode;
    public final String bitcoinRegtestHost;
    public final String referralId;
    public final boolean useDevMode;
    public final boolean useDevModeHeader;
    public final boolean useDevPrivilegeKeys;
    public final boolean dumpStatistics;
    public final boolean ignoreDevMsg;
    public final List<String> providers;
    public final List<String> seedNodes;
    public final List<String> banList;
    public final boolean useLocalhostForP2P;
    public final int maxConnections;
    public final String envelopeLimitsGlobalDefault;
    public final String envelopeLimitsGlobalUnknownPeers;
    public final String envelopeLimitsGlobalOverrides;
    public final String envelopeLimitsConnectionDefault;
    public final String envelopeLimitsConnectionOverrides;
    public final String socks5ProxyXmrAddress;
    public final String socks5ProxyHttpAddress;
    public final File torrcFile;
    public final String torrcOptions;
    public final String hiddenServiceFlags;
    public final String hiddenServiceParams;
    public final String torControlHost;
    public final int torControlPort;
    public final String torControlPassword;
    public final File torControlCookieFile;
    public final boolean useTorControlSafeCookieAuth;
    public final boolean torStreamIsolation;
    public final int msgThrottlePerSec;
    public final int msgThrottlePer10Sec;
    public final int sendMsgThrottleTrigger;
    public final int sendMsgThrottleSleep;
    public final String xmrNode;
    public final String xmrNodeUsername;
    public final String xmrNodePassword;
    public final String xmrNodes;
    public final String btczNodeHost;
    public final int btczNodePort;
    public final String btczNodeUsername;
    public final String btczNodePassword;
    public final boolean btczRunNode;
    public final boolean practice;
    public final String btczNodeBinary;
    public final int btczNodePrune;
    public final boolean btczNodeBootstrap;
    public final String btczNodeArgs;
    public final String btczNetwork;
    public final String btczFloatFundAddress;
    public final String btcFloatFundAddress;
    public final String ltcFloatFundAddress;
    public final String btcNodeHost;
    public final int btcNodePort;
    public final String btcNodeUsername;
    public final String btcNodePassword;
    public final String btcNodeWallet;
    public final boolean btcRunNode;
    public final boolean startMinimized;
    public final String tradeAlertServiceUrl;
    public final String btcNodeBinary;
    public final String btcNodeArgs;
    public final String ltcNodeHost;
    public final int ltcNodePort;
    public final String ltcNodeUsername;
    public final String ltcNodePassword;
    public final String ltcNodeWallet;
    public final boolean ltcRunNode;
    public final String ltcNodeBinary;
    public final String ltcNodeArgs;
    public final String btcSwapNode;
    public final String ltcSwapNode;
    public final boolean btcPublicServers;
    public final String btcElectrumServers;
    public final boolean ltcPublicServers;
    public final String ltcElectrumServers;
    public final boolean useNativeXmrWallet;
    public final boolean useNativeXmrWalletOptionSetExplicitly;
    public final boolean xmrStreamIsolation;
    public final UseTorForXmr useTorForXmr;
    public final boolean useTorForXmrOptionSetExplicitly;
    public final String socks5DiscoverMode;
    public final boolean useAllProvidedNodes;
    public final String userAgent;
    public final int numConnectionsForBtc;
    public final String apiPassword;
    public final int apiPort;
    public final String apiBindAddress;
    public final boolean apiHiddenService;
    public final boolean apiHiddenServiceBeforeLogin;
    public final int apiHiddenServicePort;
    public final boolean preventPeriodicShutdownAtSeedNode;
    public final boolean republishMailboxEntries;
    public final boolean bypassMempoolValidation;
    public final boolean passwordRequired;
    public final boolean updateXmrBinaries;
    public final String xmrBlockchainPath;
    public final boolean disableRateLimits;

    // Properties derived from options but not exposed as options themselves
    public final File torDir;
    public final File walletDir;
    public final File storageDir;
    public final File keyStorageDir;

    // The parser that will be used to parse both cmd line and config file options
    private final OptionParser parser = new OptionParser();

    /**
     * Create a new {@link Config} instance using a randomly-generated default
     * {@value APP_NAME} and a newly-created temporary directory as the default
     * {@value USER_DATA_DIR} along with any command line arguments. This constructor is
     * primarily useful in test code, where no references or modifications should be made
     * to the actual system user data directory and/or real Haveno application data
     * directory. Most production use cases will favor calling the
     * {@link #Config(String, File, String...)} constructor directly.
     * @param args zero or more command line arguments in the form "--optName=optValue"
     * @throws ConfigException if any problems are encountered during option parsing
     * @see #Config(String, File, String...)
     */
    public Config(String... args) {
        // ExchangeZ: temporary configs (tests and tools) keep Haveno's Monero default
        this(randomAppName(), tempUserDataDir(), BaseCurrencyNetwork.XMR_MAINNET, args);
    }

    /**
     * Create a new {@link Config} instance with the given default {@value APP_NAME} and
     * {@value USER_DATA_DIR} values along with any command line arguments, typically
     * those supplied via a Haveno application's main() method.
     * <p/>
     * This constructor performs all parsing of command line options and config file
     * options, assuming the default config file exists or a custom config file has been
     * specified via the {@value CONFIG_FILE} option and exists. For any options that
     * are present both at the command line and in the config file, the command line value
     * will take precedence. Note that the {@value HELP} and {@value CONFIG_FILE} options
     * are supported only at the command line and are disallowed within the config file
     * itself.
     * @param defaultAppName typically "Haveno" or similar
     * @param defaultUserDataDir typically the OS-specific user data directory location
     * @param args zero or more command line arguments in the form "--optName=optValue"
     * @throws ConfigException if any problems are encountered during option parsing
     */
    public Config(String defaultAppName, File defaultUserDataDir, String... args) {
        // ExchangeZ: the app runs on BitcoinZ unless a Monero network is chosen
        this(defaultAppName, defaultUserDataDir, BaseCurrencyNetwork.BTCZ_MAINNET, args);
    }

    private Config(String defaultAppName, File defaultUserDataDir, BaseCurrencyNetwork defaultBaseCurrencyNetwork,
                   String... args) {
        this.defaultAppName = defaultAppName;
        this.defaultUserDataDir = defaultUserDataDir;
        this.defaultAppDataDir = new File(defaultUserDataDir, defaultAppName);
        this.defaultConfigFile = absoluteConfigFile(defaultAppDataDir, DEFAULT_CONFIG_FILE_NAME);

        AbstractOptionSpec<Void> helpOpt =
                parser.accepts(HELP, "Print this help text")
                        .forHelp();

        ArgumentAcceptingOptionSpec<String> configFileOpt =
                parser.accepts(CONFIG_FILE, format("Specify configuration file. " +
                        "Relative paths will be prefixed by %s location.", APP_DATA_DIR))
                        .withRequiredArg()
                        .ofType(String.class)
                        .defaultsTo(DEFAULT_CONFIG_FILE_NAME);

        ArgumentAcceptingOptionSpec<String> appNameOpt =
                parser.accepts(APP_NAME, "Application name")
                        .withRequiredArg()
                        .ofType(String.class)
                        .defaultsTo(this.defaultAppName);

        ArgumentAcceptingOptionSpec<File> userDataDirOpt =
                parser.accepts(USER_DATA_DIR, "User data directory")
                        .withRequiredArg()
                        .ofType(File.class)
                        .defaultsTo(this.defaultUserDataDir);

        ArgumentAcceptingOptionSpec<File> appDataDirOpt =
                parser.accepts(APP_DATA_DIR, "Application data directory")
                        .withRequiredArg()
                        .ofType(File.class)
                        .defaultsTo(defaultAppDataDir);

        ArgumentAcceptingOptionSpec<Integer> nodePortOpt =
                parser.accepts(NODE_PORT, "Port to listen on")
                        .withRequiredArg()
                        .ofType(Integer.class)
                        .defaultsTo(9999);

        ArgumentAcceptingOptionSpec<String> hiddenServiceAddressOpt =
                parser.accepts(HIDDEN_SERVICE_ADDRESS, "Hidden Service Address to listen on. Outbound connections use the " +
                        "SOCKS port reported by the Tor at --torControlPort, or port 9050 on --torControlHost when no control port is given.")
                        .withRequiredArg()
                        .ofType(String.class)
                        .defaultsTo("");

        // readable is checked first because a key which only tor can reach would be reported as missing
        ArgumentAcceptingOptionSpec<Path> hiddenServiceKeyFileOpt =
                parser.accepts(HIDDEN_SERVICE_KEY_FILE, "The key file of the onion service at --" + HIDDEN_SERVICE_ADDRESS +
                        " (hs_ed25519_secret_key in its HiddenServiceDir), with which the node proves its onion address to peers")
                        .withRequiredArg()
                        .describedAs("File")
                        .withValuesConvertedBy(new PathConverter(PathProperties.READABLE, PathProperties.FILE_EXISTING));

        ArgumentAcceptingOptionSpec<Integer> walletRpcBindPortOpt =
                parser.accepts(WALLET_RPC_BIND_PORT, "Port to bind the wallet RPC on")
                        .withRequiredArg()
                        .ofType(int.class)
                        .defaultsTo(UNSPECIFIED_PORT);

        ArgumentAcceptingOptionSpec<Integer> maxMemoryOpt =
                parser.accepts(MAX_MEMORY, "Max. permitted memory (used only by headless versions)")
                        .withRequiredArg()
                        .ofType(int.class)
                        .defaultsTo(1200);

        ArgumentAcceptingOptionSpec<String> logLevelOpt =
                parser.accepts(LOG_LEVEL, "Set logging level")
                        .withRequiredArg()
                        .ofType(String.class)
                        .describedAs("OFF|ALL|ERROR|WARN|INFO|DEBUG|TRACE")
                        .defaultsTo(Level.INFO.levelStr);

        ArgumentAcceptingOptionSpec<Boolean> dumpHeapOnOutOfMemoryErrorOpt =
                parser.accepts(DUMP_HEAP_ON_OUT_OF_MEMORY_ERROR,
                        "Dump the Java heap to the application data directory on out-of-memory errors " +
                                "(may contain sensitive data and require substantial disk space)")
                        .withRequiredArg()
                        .ofType(Boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<String> bannedXmrNodesOpt =
                parser.accepts(BANNED_XMR_NODES, "List Bitcoin nodes to ban")
                        .withRequiredArg()
                        .ofType(String.class)
                        .withValuesSeparatedBy(',')
                        .describedAs("host:port[,...]");

        ArgumentAcceptingOptionSpec<String> bannedPriceRelayNodesOpt =
                parser.accepts(BANNED_PRICE_RELAY_NODES, "List Haveno price nodes to ban")
                        .withRequiredArg()
                        .ofType(String.class)
                        .withValuesSeparatedBy(',')
                        .describedAs("host:port[,...]");

        ArgumentAcceptingOptionSpec<String> bannedSeedNodesOpt =
                parser.accepts(BANNED_SEED_NODES, "List Haveno seed nodes to ban")
                        .withRequiredArg()
                        .ofType(String.class)
                        .withValuesSeparatedBy(',')
                        .describedAs("host:port[,...]");

        //noinspection rawtypes
        ArgumentAcceptingOptionSpec<Enum> baseCurrencyNetworkOpt =
                parser.accepts(BASE_CURRENCY_NETWORK, "Base currency network")
                        .withRequiredArg()
                        .ofType(BaseCurrencyNetwork.class)
                        .withValuesConvertedBy(new EnumValueConverter(BaseCurrencyNetwork.class))
                        .defaultsTo(defaultBaseCurrencyNetwork);

        ArgumentAcceptingOptionSpec<Boolean> ignoreLocalXmrNodeOpt = // TODO: update this to ignore local XMR node
                parser.accepts(IGNORE_LOCAL_XMR_NODE,
                        "If set to true a Monero node running locally will be ignored")
                        .withRequiredArg()
                        .ofType(Boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<String> bitcoinRegtestHostOpt = // TODO: remove?
                parser.accepts(BITCOIN_REGTEST_HOST, "Bitcoin Core node when using XMR_STAGENET network")
                        .withRequiredArg()
                        .ofType(String.class)
                        .describedAs("host[:port]")
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> referralIdOpt =
                parser.accepts(REFERRAL_ID, "Optional Referral ID (e.g. for API users or pro market makers)")
                        .withRequiredArg()
                        .ofType(String.class)
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Boolean> useDevModeOpt =
                parser.accepts(USE_DEV_MODE,
                        "Enables dev mode which is used for convenience for developer testing")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Boolean> useDevModeHeaderOpt =
                parser.accepts(USE_DEV_MODE_HEADER,
                        "Use dev mode css scheme to distinguish dev instances.")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Boolean> useDevPrivilegeKeysOpt =
                parser.accepts(USE_DEV_PRIVILEGE_KEYS, "If set to true all privileged features requiring a private " +
                        "key to be enabled are overridden by a dev key pair (This is for developers only!)")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Boolean> dumpStatisticsOpt =
                parser.accepts(DUMP_STATISTICS, "If set to true dump trade statistics to a json file in appDataDir")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Boolean> ignoreDevMsgOpt =
                parser.accepts(IGNORE_DEV_MSG, "If set to true all signed " +
                        "network_messages from haveno developers are ignored (Global " +
                        "alert, Version update alert, Filters for offers, nodes or " +
                        "trading account data)")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<String> providersOpt =
                parser.accepts(PROVIDERS, "List custom pricenodes")
                        .withRequiredArg()
                        .withValuesSeparatedBy(',')
                        .describedAs("host:port[,...]");

        ArgumentAcceptingOptionSpec<String> seedNodesOpt =
                parser.accepts(SEED_NODES, "Override hard coded seed nodes as comma separated list e.g. " +
                        "'rxdkppp3vicnbgqt.onion:8002,mfla72c4igh5ta2t.onion:8002'")
                        .withRequiredArg()
                        .withValuesSeparatedBy(',')
                        .describedAs("host:port[,...]");

        ArgumentAcceptingOptionSpec<String> banListOpt =
                parser.accepts(BAN_LIST, "Nodes to exclude from network connections.")
                        .withRequiredArg()
                        .withValuesSeparatedBy(',')
                        .describedAs("host:port[,...]");

        ArgumentAcceptingOptionSpec<Boolean> useLocalhostForP2POpt =
                parser.accepts(USE_LOCALHOST_FOR_P2P, "Use localhost P2P network for development. Only available for non-XMR_MAINNET configuration.")
                        .availableIf(BASE_CURRENCY_NETWORK)
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Integer> maxConnectionsOpt =
                parser.accepts(MAX_CONNECTIONS, "Max. connections a peer will try to keep")
                        .withRequiredArg()
                        .ofType(int.class)
                        .defaultsTo(12);

        ArgumentAcceptingOptionSpec<String> envelopeLimitsGlobalDefaultOpt =
                parser.accepts(ENVELOPE_LIMITS_GLOBAL_DEFAULT, "Default global rate limits for all envelope types. " +
                        "Format: ratePerSec,burstCapacity,numStrikes. Set to '0' for no limit.")
                        .withRequiredArg()
                        .defaultsTo("0");

        ArgumentAcceptingOptionSpec<String> envelopeLimitsGlobalUnknownPeersOpt =
                parser.accepts(ENVELOPE_LIMITS_GLOBAL_UNKNOWN_PEERS, "Global rate limits applied only to messages from unknown peers. " +
                        "Format: ratePerSec,burstCapacity,numStrikes.")
                        .withRequiredArg()
                        .defaultsTo("50,10000,0");

        ArgumentAcceptingOptionSpec<String> envelopeLimitsGlobalOverridesOpt =
                parser.accepts(ENVELOPE_LIMITS_GLOBAL_OVERRIDES, "Global rate limit overrides for specific envelope types. " +
                        "Format: EnvelopeName=ratePerSec,burstCapacity,numStrikes[;...]")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> envelopeLimitsConnectionDefaultOpt =
                parser.accepts(ENVELOPE_LIMITS_CONNECTION_DEFAULT, "Default rate limits applied per individual peer connection. " +
                        "Format: ratePerSec,burstCapacity,numStrikes. Set to '0' for no limit.")
                        .withRequiredArg()
                        .defaultsTo("0");

        ArgumentAcceptingOptionSpec<String> envelopeLimitsConnectionOverridesOpt =
                parser.accepts(ENVELOPE_LIMITS_CONNECTION_OVERRIDES, "Per-connection rate limit overrides for specific envelope types. " +
                        "Format: EnvelopeName=ratePerSec,burstCapacity,numStrikes[;...]")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> socks5ProxyXmrAddressOpt =
                parser.accepts(SOCKS_5_PROXY_XMR_ADDRESS, "A proxy address to be used for Monero network.")
                        .withRequiredArg()
                        .describedAs("host:port or [ipv6]:port")
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> socks5ProxyHttpAddressOpt =
                parser.accepts(SOCKS_5_PROXY_HTTP_ADDRESS,
                        "A proxy address to be used for Http requests (should be non-Tor)")
                        .withRequiredArg()
                        .describedAs("host:port or [ipv6]:port")
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Path> torrcFileOpt =
                parser.accepts(TORRC_FILE, "An existing torrc-file to be sourced for Tor. Note that torrc-entries, " +
                        "which are critical to Haveno's correct operation, cannot be overwritten.")
                        .withRequiredArg()
                        .describedAs("File")
                        .withValuesConvertedBy(new PathConverter(PathProperties.FILE_EXISTING, PathProperties.READABLE));

        ArgumentAcceptingOptionSpec<String> torrcOptionsOpt =
                parser.accepts(TORRC_OPTIONS, "A list of torrc-entries to amend to Haveno's torrc. Note that " +
                        "torrc-entries, which are critical to Haveno's flawless operation, cannot be overwritten. " +
                        "[torrc options line, torrc option, ...]")
                        .withRequiredArg()
                        .withValuesConvertedBy(RegexMatcher.regex("^([^\\s,]+\\s[^,]+,?\\s*)+$"))
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> hiddenServiceFlagsOpt =
                parser.accepts(HIDDEN_SERVICE_FLAGS, "Flags for the dynamic Tor hidden service (added via ADD_ONION).")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> hiddenServiceParamsOpt =
                parser.accepts(HIDDEN_SERVICE_PARAMS, "Parameters for the dynamic Tor hidden service (added via ADD_ONION).")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> torControlHostOpt =
                parser.accepts(TOR_CONTROL_HOST, "The control hostname of an already running Tor service to be used by Haveno.")
                        .withRequiredArg()
                        .defaultsTo("127.0.0.1");

        ArgumentAcceptingOptionSpec<Integer> torControlPortOpt =
                parser.accepts(TOR_CONTROL_PORT,
                        "The control port of an already running Tor service to be used by Haveno.")
                        .availableUnless(TORRC_FILE, TORRC_OPTIONS)
                        .withRequiredArg()
                        .ofType(int.class)
                        .describedAs("port")
                        .defaultsTo(UNSPECIFIED_PORT);

        ArgumentAcceptingOptionSpec<String> torControlPasswordOpt =
                parser.accepts(TOR_CONTROL_PASSWORD, "The password for controlling the already running Tor service.")
                        .availableIf(TOR_CONTROL_PORT)
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Path> torControlCookieFileOpt =
                parser.accepts(TOR_CONTROL_COOKIE_FILE, "The cookie file for authenticating against the already " +
                        "running Tor service. Use in conjunction with --" + TOR_CONTROL_USE_SAFE_COOKIE_AUTH)
                        .availableIf(TOR_CONTROL_PORT)
                        .availableUnless(TOR_CONTROL_PASSWORD)
                        .withRequiredArg()
                        .describedAs("File")
                        .withValuesConvertedBy(new PathConverter(PathProperties.FILE_EXISTING, PathProperties.READABLE));

        OptionSpecBuilder torControlUseSafeCookieAuthOpt =
                parser.accepts(TOR_CONTROL_USE_SAFE_COOKIE_AUTH,
                        "Use the SafeCookie method when authenticating to the already running Tor service.")
                        .availableIf(TOR_CONTROL_COOKIE_FILE);

        OptionSpecBuilder torStreamIsolationOpt =
                parser.accepts(TOR_STREAM_ISOLATION, "Use stream isolation for Tor [experimental!].");

        ArgumentAcceptingOptionSpec<Integer> msgThrottlePerSecOpt =
                parser.accepts(MSG_THROTTLE_PER_SEC, "Message throttle per sec for connection class")
                        .withRequiredArg()
                        .ofType(int.class)
                        // With PERMITTED_MESSAGE_SIZE of 200kb results in bandwidth of 40MB/sec or 5 mbit/sec
                        .defaultsTo(200);

        ArgumentAcceptingOptionSpec<Integer> msgThrottlePer10SecOpt =
                parser.accepts(MSG_THROTTLE_PER_10_SEC, "Message throttle per 10 sec for connection class")
                        .withRequiredArg()
                        .ofType(int.class)
                        // With PERMITTED_MESSAGE_SIZE of 200kb results in bandwidth of 20MB/sec or 2.5 mbit/sec
                        .defaultsTo(1000);

        ArgumentAcceptingOptionSpec<Integer> sendMsgThrottleTriggerOpt =
                parser.accepts(SEND_MSG_THROTTLE_TRIGGER, "Time in ms when we trigger a sleep if 2 messages are sent")
                        .withRequiredArg()
                        .ofType(int.class)
                        .defaultsTo(20); // Time in ms when we trigger a sleep if 2 messages are sent

        ArgumentAcceptingOptionSpec<Integer> sendMsgThrottleSleepOpt =
                parser.accepts(SEND_MSG_THROTTLE_SLEEP, "Pause in ms to sleep if we get too many messages to send")
                        .withRequiredArg()
                        .ofType(int.class)
                        .defaultsTo(50); // Pause in ms to sleep if we get too many messages to send

        ArgumentAcceptingOptionSpec<String> xmrNodeOpt =
                parser.accepts(XMR_NODE, "URI of custom Monero node to use")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> xmrNodeUsernameOpt =
                parser.accepts(XMR_NODE_USERNAME, "Username of custom Monero node to use")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> xmrNodePasswordOpt =
                parser.accepts(XMR_NODE_PASSWORD, "Password of custom Monero node to use")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> xmrNodesOpt =
                parser.accepts(XMR_NODES, "Custom nodes used for Monero as comma separated IP addresses.")
                        .withRequiredArg()
                        .describedAs("ip[,...]")
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> btczNodeHostOpt =
                parser.accepts(BTCZ_NODE_HOST, "Host of the BitcoinZ node (bitcoinzd) to use")
                        .withRequiredArg()
                        .defaultsTo(DEFAULT_BTCZ_NODE_HOST);

        ArgumentAcceptingOptionSpec<Integer> btczNodePortOpt =
                parser.accepts(BTCZ_NODE_PORT, "RPC port of the BitcoinZ node (default: 1979 on mainnet, 11979 on testnet and regtest)")
                        .withRequiredArg()
                        .ofType(int.class)
                        .defaultsTo(0);

        ArgumentAcceptingOptionSpec<String> btczNodeUsernameOpt =
                parser.accepts(BTCZ_NODE_USERNAME, "RPC username of the BitcoinZ node (rpcuser in bitcoinz.conf)")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> btczNodePasswordOpt =
                parser.accepts(BTCZ_NODE_PASSWORD, "RPC password of the BitcoinZ node (rpcpassword in bitcoinz.conf)")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Boolean> btczRunNodeOpt =
                parser.accepts(BTCZ_RUN_NODE, "Run the BitcoinZ node that comes with the app when no node password is set " +
                        "(default: true)")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(true);

        ArgumentAcceptingOptionSpec<String> btczNodeBinaryOpt =
                parser.accepts(BTCZ_NODE_BINARY, "Path of the bitcoinzd program the app runs (default: the one installed with the app)")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Integer> btczNodePruneOpt =
                parser.accepts(BTCZ_NODE_PRUNE, "For the BitcoinZ node the app runs: keep only about this many MB of old blocks, " +
                        "at least 550 (default: 0, keep all blocks)")
                        .withRequiredArg()
                        .ofType(int.class)
                        .defaultsTo(0);

        ArgumentAcceptingOptionSpec<Boolean> btczNodeBootstrapOpt =
                parser.accepts(BTCZ_NODE_BOOTSTRAP, "For the BitcoinZ mainnet node the app runs: on its first start, download the " +
                        "community's copy of the chain and let the node import it, which is faster than syncing it from peers " +
                        "(default: true)")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(true);

        ArgumentAcceptingOptionSpec<String> btczNodeArgsOpt =
                parser.accepts(BTCZ_NODE_ARGS, "Extra options for the BitcoinZ node the app runs, separated by commas, " +
                        "e.g. addnode=127.0.0.1:12000 for a test network")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Boolean> practiceOpt =
                parser.accepts(PRACTICE, "Start in practice mode: a private BitcoinZ network on this computer with pretend coins, " +
                        "in its own data folder")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<String> btczNetworkOpt =
                parser.accepts(BTCZ_NETWORK, "BitcoinZ network of the node: mainnet, testnet or regtest (default: matches the base currency network)")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> btczFloatFundAddressOpt =
                parser.accepts(BTCZ_FLOAT_FUND_ADDRESS, "BitcoinZ address of the network's float fund, which receives its share of penalties (default: the fund's address on mainnet)")
                        .withRequiredArg()
                        .defaultsTo("");

        // the float fund's addresses for its share of fees and penalties paid in Bitcoin or Litecoin, by swap traders whose security deposit is in that coin
        ArgumentAcceptingOptionSpec<String> btcFloatFundAddressOpt =
                parser.accepts(BTC_FLOAT_FUND_ADDRESS, "Bitcoin address of the network's float fund, for its share of fees and penalties paid in Bitcoin in atomic swaps (default: the fund's address on mainnet)")
                        .withRequiredArg()
                        .defaultsTo("");
        ArgumentAcceptingOptionSpec<String> ltcFloatFundAddressOpt =
                parser.accepts(LTC_FLOAT_FUND_ADDRESS, "Litecoin address of the network's float fund, for its share of fees and penalties paid in Litecoin in atomic swaps (default: the fund's address on mainnet)")
                        .withRequiredArg()
                        .defaultsTo("");

        // nodes of the other coins in atomic swaps; their network follows btczNetwork
        ArgumentAcceptingOptionSpec<String> btcNodeHostOpt =
                parser.accepts(BTC_NODE_HOST, "Host of the Bitcoin node (bitcoind) used for atomic swaps")
                        .withRequiredArg()
                        .defaultsTo(DEFAULT_BTCZ_NODE_HOST);

        ArgumentAcceptingOptionSpec<Integer> btcNodePortOpt =
                parser.accepts(BTC_NODE_PORT, "RPC port of the Bitcoin node (default: 8332 on mainnet, 18332 on testnet, 18443 on regtest)")
                        .withRequiredArg()
                        .ofType(int.class)
                        .defaultsTo(0);

        ArgumentAcceptingOptionSpec<String> btcNodeUsernameOpt =
                parser.accepts(BTC_NODE_USERNAME, "RPC username of the Bitcoin node (rpcuser in bitcoin.conf); leave empty to trade without Bitcoin swaps")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> btcNodePasswordOpt =
                parser.accepts(BTC_NODE_PASSWORD, "RPC password of the Bitcoin node (rpcpassword in bitcoin.conf)")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> btcNodeWalletOpt =
                parser.accepts(BTC_NODE_WALLET, "Name of an existing wallet on the Bitcoin node for the app to use, so coins kept there need no transfer; "
                        + "it must not be locked with a passphrase, since the app signs on its own (default: the app's own wallet, exchangez)")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> ltcNodeHostOpt =
                parser.accepts(LTC_NODE_HOST, "Host of the Litecoin node (litecoind) used for atomic swaps")
                        .withRequiredArg()
                        .defaultsTo(DEFAULT_BTCZ_NODE_HOST);

        ArgumentAcceptingOptionSpec<Integer> ltcNodePortOpt =
                parser.accepts(LTC_NODE_PORT, "RPC port of the Litecoin node (default: 9332 on mainnet, 19332 on testnet, 19443 on regtest)")
                        .withRequiredArg()
                        .ofType(int.class)
                        .defaultsTo(0);

        ArgumentAcceptingOptionSpec<String> ltcNodeUsernameOpt =
                parser.accepts(LTC_NODE_USERNAME, "RPC username of the Litecoin node (rpcuser in litecoin.conf); leave empty to trade without Litecoin swaps")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> ltcNodePasswordOpt =
                parser.accepts(LTC_NODE_PASSWORD, "RPC password of the Litecoin node (rpcpassword in litecoin.conf)")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> ltcNodeWalletOpt =
                parser.accepts(LTC_NODE_WALLET, "Name of an existing wallet on the Litecoin node for the app to use, so coins kept there need no transfer; "
                        + "it must not be locked with a passphrase, since the app signs on its own (default: the app's own wallet, exchangez)")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Boolean> btcRunNodeOpt =
                parser.accepts(BTC_RUN_NODE, "Run a pruned Bitcoin node for atomic swaps when no Bitcoin node password is set: the app downloads "
                        + "Bitcoin Core's bitcoind once, checks it, and runs it in its data folder (default: false)")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<String> btcNodeBinaryOpt =
                parser.accepts(BTC_NODE_BINARY, "Path of a bitcoind program for the Bitcoin node the app runs, instead of downloading one")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> btcNodeArgsOpt =
                parser.accepts(BTC_NODE_ARGS, "Extra options for the Bitcoin node the app runs, separated by commas, "
                        + "e.g. connect=127.0.0.1:18444 for a test network")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Boolean> ltcRunNodeOpt =
                parser.accepts(LTC_RUN_NODE, "Run a pruned Litecoin node for atomic swaps when no Litecoin node password is set: the app downloads "
                        + "Litecoin Core's litecoind once, checks it, and runs it in its data folder (default: false)")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<String> ltcNodeBinaryOpt =
                parser.accepts(LTC_NODE_BINARY, "Path of a litecoind program for the Litecoin node the app runs, instead of downloading one")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> ltcNodeArgsOpt =
                parser.accepts(LTC_NODE_ARGS, "Extra options for the Litecoin node the app runs, separated by commas, "
                        + "e.g. connect=127.0.0.1:18444 for a test network")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> btcSwapNodeOpt =
                parser.accepts(BTC_SWAP_NODE, "How atomic swaps reach Bitcoin: public (public Electrum servers), run (a pruned node the app runs) "
                        + "or own (the node in btcNodeHost etc.); empty: decided by btcNodePassword, btcPublicServers and btcRunNode")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> ltcSwapNodeOpt =
                parser.accepts(LTC_SWAP_NODE, "How atomic swaps reach Litecoin: public, run or own, as for btcSwapNode")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Boolean> btcPublicServersOpt =
                parser.accepts(BTC_PUBLIC_SERVERS, "Reach Bitcoin through public Electrum servers for atomic swaps, with a wallet kept by the app, "
                        + "when no Bitcoin node password is set (default: false)")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<String> btcElectrumServersOpt =
                parser.accepts(BTC_ELECTRUM_SERVERS, "Bitcoin Electrum servers to use instead of the built-in list, separated by commas, "
                        + "each host:port:s (TLS) or host:port:t (plain)")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Boolean> ltcPublicServersOpt =
                parser.accepts(LTC_PUBLIC_SERVERS, "Reach Litecoin through public Electrum servers for atomic swaps, with a wallet kept by the app, "
                        + "when no Litecoin node password is set (default: false)")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<String> ltcElectrumServersOpt =
                parser.accepts(LTC_ELECTRUM_SERVERS, "Litecoin Electrum servers to use instead of the built-in list, separated by commas, "
                        + "each host:port:s (TLS) or host:port:t (plain)")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<String> tradeAlertServiceUrlOpt =
                parser.accepts(TRADE_ALERT_SERVICE_URL, "Address of the alert service that sends Telegram and Discord trade alerts")
                        .withRequiredArg()
                        .defaultsTo(DEFAULT_TRADE_ALERT_SERVICE_URL);

        ArgumentAcceptingOptionSpec<Boolean> startMinimizedOpt =
                parser.accepts(START_MINIMIZED, "Start with the window minimized (to the tray if the app keeps running there); "
                        + "used when the app starts at login (default: false)")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Boolean> useNativeXmrWalletOpt =
                parser.accepts(USE_NATIVE_XMR_WALLET, "Use the native Monero wallet library instead of monero-wallet-rpc (overrides the setting in the UI)")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Boolean> xmrStreamIsolationOpt =
                parser.accepts(XMR_STREAM_ISOLATION, "Sync each Monero wallet over its own Tor circuit using SOCKS stream isolation.")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        //noinspection rawtypes
        ArgumentAcceptingOptionSpec<Enum> useTorForXmrOpt =
                parser.accepts(USE_TOR_FOR_XMR, "Configure TOR for Monero connections, one of: after_sync, off, or on.")
                        .withRequiredArg()
                        .ofType(UseTorForXmr.class)
                        .withValuesConvertedBy(new EnumValueConverter(UseTorForXmr.class))
                        .defaultsTo(UseTorForXmr.AFTER_SYNC);

        ArgumentAcceptingOptionSpec<String> socks5DiscoverModeOpt =
                parser.accepts(SOCKS5_DISCOVER_MODE, "Specify discovery mode for Bitcoin nodes. " +
                        "One or more of: [ADDR, DNS, ONION, ALL] (comma separated, they get OR'd together).")
                        .withRequiredArg()
                        .describedAs("mode[,...]")
                        .defaultsTo("ALL");

        ArgumentAcceptingOptionSpec<Boolean> useAllProvidedNodesOpt =
                parser.accepts(USE_ALL_PROVIDED_NODES,
                        "Set to true if connection of bitcoin nodes should include clear net nodes")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<String> userAgentOpt =
                parser.accepts(USER_AGENT,
                        "User agent at btc node connections")
                        .withRequiredArg()
                        .defaultsTo("Haveno");

        ArgumentAcceptingOptionSpec<Integer> numConnectionsForBtcOpt =
                parser.accepts(NUM_CONNECTIONS_FOR_BTC, "Number of connections to the Bitcoin network")
                        .withRequiredArg()
                        .ofType(int.class)
                        .defaultsTo(DEFAULT_NUM_CONNECTIONS_FOR_BTC);

        ArgumentAcceptingOptionSpec<String> apiPasswordOpt =
                parser.accepts(API_PASSWORD, "gRPC API password")
                        .withRequiredArg()
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Integer> apiPortOpt =
                parser.accepts(API_PORT, "gRPC API port")
                        .withRequiredArg()
                        .ofType(Integer.class)
                        .defaultsTo(9998);

        ArgumentAcceptingOptionSpec<String> apiBindAddressOpt =
                parser.accepts(API_BIND_ADDRESS, "gRPC API bind address; anything but loopback exposes full wallet access to that network")
                        .withRequiredArg()
                        .defaultsTo("127.0.0.1");

        ArgumentAcceptingOptionSpec<Boolean> apiHiddenServiceOpt =
                parser.accepts(API_HIDDEN_SERVICE,
                        "Publish the gRPC API as a Tor hidden service; bundled Tor waits for account login by default")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Boolean> apiHiddenServiceBeforeLoginOpt =
                parser.accepts(API_HIDDEN_SERVICE_BEFORE_LOGIN,
                        "Allow the API hidden service before login using startup Tor configuration or defaults; " +
                        "encrypted bridge preferences cannot be applied to that shared Tor session")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Integer> apiHiddenServicePortOpt =
                parser.accepts(API_HIDDEN_SERVICE_PORT,
                        "Port of the API hidden service, forwarded to the same local port (defaults to --" + API_PORT + ")")
                        .withRequiredArg()
                        .ofType(Integer.class)
                        .describedAs("port");

        ArgumentAcceptingOptionSpec<Boolean> preventPeriodicShutdownAtSeedNodeOpt =
                parser.accepts(PREVENT_PERIODIC_SHUTDOWN_AT_SEED_NODE,
                        "Prevents periodic shutdown at seed nodes")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Boolean> republishMailboxEntriesOpt =
                parser.accepts(REPUBLISH_MAILBOX_ENTRIES,
                        "Republish mailbox messages at startup")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Boolean> bypassMempoolValidationOpt =
                parser.accepts(BYPASS_MEMPOOL_VALIDATION,
                        "Prevents mempool check of trade parameters")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Boolean> passwordRequiredOpt =
                parser.accepts(PASSWORD_REQUIRED,
                        "Requires a password for creating a Haveno account")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        ArgumentAcceptingOptionSpec<Boolean> updateXmrBinariesOpt =
                parser.accepts(UPDATE_XMR_BINARIES,
                        "Update Monero binaries if applicable")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(true);

        ArgumentAcceptingOptionSpec<String> xmrBlockchainPathOpt =
                parser.accepts(XMR_BLOCKCHAIN_PATH,
                        "Path to Monero blockchain when using local Monero node")
                        .withRequiredArg()
                        .ofType(String.class)
                        .defaultsTo("");

        ArgumentAcceptingOptionSpec<Boolean> disableRateLimits =
                parser.accepts(DISABLE_RATE_LIMITS,
                        "Disables all API rate limits")
                        .withRequiredArg()
                        .ofType(boolean.class)
                        .defaultsTo(false);

        try {
            CompositeOptionSet options = new CompositeOptionSet();

            // Parse command line options
            OptionSet cliOpts = parser.parse(args);
            options.addOptionSet(cliOpts);

            // Option parsing is strict at the command line, but we relax it now for any
            // subsequent config file processing. This is for compatibility with pre-1.2.6
            // versions that allowed unrecognized options in the haveno.properties config
            // file and because it follows suit with Bitcoin Core's config file behavior.
            parser.allowsUnrecognizedOptions();

            // Parse config file specified at the command line only if it was specified as
            // an absolute path. Otherwise, the config file will be processed later below.
            File configFile = null;
            OptionSpec<?>[] disallowedOpts = new OptionSpec<?>[]{helpOpt, configFileOpt};
            final boolean cliHasConfigFileOpt = cliOpts.has(configFileOpt);
            boolean configFileHasBeenProcessed = false;
            if (cliHasConfigFileOpt) {
                configFile = new File(cliOpts.valueOf(configFileOpt));
                if (configFile.isAbsolute()) {
                    Optional<OptionSet> configFileOpts = parseOptionsFrom(configFile, disallowedOpts);
                    if (configFileOpts.isPresent()) {
                        options.addOptionSet(configFileOpts.get());
                        configFileHasBeenProcessed = true;
                    }
                }
            }

            // Assign values to the following "data dir properties". If a
            // relatively-pathed config file was specified at the command line, any
            // entries it has for these options will be ignored, as it has not been
            // processed yet.
            // practice mode is chosen at the command line (the practice shortcut), and keeps its own data folder
            this.practice = cliOpts.valueOf(practiceOpt);
            // practice data always lives in a folder of its own, whatever name or folder is given, so starting practice
            // over (which empties its folder) can never touch the real app's data
            String givenAppName = practice && !cliOpts.has(appNameOpt) ? defaultAppName : options.valueOf(appNameOpt);
            this.appName = practice && !givenAppName.endsWith(PRACTICE_APP_NAME_SUFFIX) ? givenAppName + PRACTICE_APP_NAME_SUFFIX : givenAppName;
            this.userDataDir = options.valueOf(userDataDirOpt);
            File givenAppDataDir = options.has(appDataDirOpt) ? options.valueOf(appDataDirOpt) : new File(userDataDir, appName);
            if (practice && !givenAppDataDir.getName().endsWith(PRACTICE_APP_NAME_SUFFIX)) {
                givenAppDataDir = new File(givenAppDataDir.getAbsoluteFile().getParentFile(), givenAppDataDir.getName() + PRACTICE_APP_NAME_SUFFIX);
            }
            this.appDataDir = mkAppDataDir(givenAppDataDir);

            // If the config file has not yet been processed, either because a relative
            // path was provided at the command line, or because no value was provided at
            // the command line, attempt to process the file now, falling back to the
            // default config file location if none was specified at the command line.
            if (!configFileHasBeenProcessed) {
                configFile = cliHasConfigFileOpt && !configFile.isAbsolute() ?
                        absoluteConfigFile(appDataDir, configFile.getPath()) :
                        absoluteConfigFile(appDataDir, DEFAULT_CONFIG_FILE_NAME);
                Optional<OptionSet> configFileOpts = parseOptionsFrom(configFile, disallowedOpts);
                configFileOpts.ifPresent(options::addOptionSet);
            }

            // Assign all remaining properties, with command line options taking
            // precedence over those provided in the config file (if any)
            this.helpRequested = options.has(helpOpt);
            this.configFile = configFile;
            this.nodePort = practice && !options.has(nodePortOpt) ? PRACTICE_NODE_PORT : options.valueOf(nodePortOpt);
            this.hiddenServiceAddress = options.valueOf(hiddenServiceAddressOpt).toLowerCase(Locale.ROOT); // the form which the onion service key proves
            this.hiddenServiceKeyFile = options.has(hiddenServiceKeyFileOpt) ?
                    options.valueOf(hiddenServiceKeyFileOpt).toFile() : null;
            this.walletRpcBindPort = options.valueOf(walletRpcBindPortOpt);
            this.maxMemory = options.valueOf(maxMemoryOpt);
            this.dumpHeapOnOutOfMemoryError = options.valueOf(dumpHeapOnOutOfMemoryErrorOpt);
            this.logLevel = options.valueOf(logLevelOpt);
            this.bannedXmrNodes = options.valuesOf(bannedXmrNodesOpt);
            this.bannedPriceRelayNodes = options.valuesOf(bannedPriceRelayNodesOpt);
            this.bannedSeedNodes = options.valuesOf(bannedSeedNodesOpt);
            this.baseCurrencyNetwork = practice ? BaseCurrencyNetwork.BTCZ_LOCAL : (BaseCurrencyNetwork) options.valueOf(baseCurrencyNetworkOpt);
            this.networkParameters = baseCurrencyNetwork.getParameters();
            this.ignoreLocalXmrNode = options.valueOf(ignoreLocalXmrNodeOpt);
            this.bitcoinRegtestHost = options.valueOf(bitcoinRegtestHostOpt);
            this.torrcFile = options.has(torrcFileOpt) ? options.valueOf(torrcFileOpt).toFile() : null;
            this.torrcOptions = options.valueOf(torrcOptionsOpt);
            this.hiddenServiceFlags = options.valueOf(hiddenServiceFlagsOpt);
            this.hiddenServiceParams = options.valueOf(hiddenServiceParamsOpt);
            this.torControlHost = options.valueOf(torControlHostOpt);
            this.torControlPort = options.valueOf(torControlPortOpt);
            this.torControlPassword = options.valueOf(torControlPasswordOpt);
            this.torControlCookieFile = options.has(torControlCookieFileOpt) ?
                    options.valueOf(torControlCookieFileOpt).toFile() : null;
            this.useTorControlSafeCookieAuth = options.has(torControlUseSafeCookieAuthOpt);
            this.torStreamIsolation = options.has(torStreamIsolationOpt);
            this.referralId = options.valueOf(referralIdOpt);
            this.useDevMode = options.valueOf(useDevModeOpt);
            this.useDevModeHeader = options.valueOf(useDevModeHeaderOpt);
            // practice mode's robot arbitrator is registered with the development key, like other local test networks
            this.useDevPrivilegeKeys = practice || options.valueOf(useDevPrivilegeKeysOpt);
            this.dumpStatistics = options.valueOf(dumpStatisticsOpt);
            this.ignoreDevMsg = options.valueOf(ignoreDevMsgOpt);
            this.providers = practice && !options.has(providersOpt) ? List.of("http://127.0.0.1:" + PRACTICE_PRICE_PORT + "/") : options.valuesOf(providersOpt);
            this.seedNodes = practice && !options.has(seedNodesOpt) ? List.of("localhost:" + PRACTICE_SEED_NODE_PORT) : options.valuesOf(seedNodesOpt);
            this.banList = options.valuesOf(banListOpt);
            this.useLocalhostForP2P = !this.baseCurrencyNetwork.isMainnet() && (practice || options.valueOf(useLocalhostForP2POpt));
            this.maxConnections = options.valueOf(maxConnectionsOpt);
            this.envelopeLimitsGlobalDefault = options.valueOf(envelopeLimitsGlobalDefaultOpt);
            this.envelopeLimitsGlobalUnknownPeers = options.valueOf(envelopeLimitsGlobalUnknownPeersOpt);
            this.envelopeLimitsGlobalOverrides = options.valueOf(envelopeLimitsGlobalOverridesOpt);
            this.envelopeLimitsConnectionDefault = options.valueOf(envelopeLimitsConnectionDefaultOpt);
            this.envelopeLimitsConnectionOverrides = options.valueOf(envelopeLimitsConnectionOverridesOpt);
            this.socks5ProxyXmrAddress = options.valueOf(socks5ProxyXmrAddressOpt);
            this.socks5ProxyHttpAddress = options.valueOf(socks5ProxyHttpAddressOpt);
            this.msgThrottlePerSec = options.valueOf(msgThrottlePerSecOpt);
            this.msgThrottlePer10Sec = options.valueOf(msgThrottlePer10SecOpt);
            this.sendMsgThrottleTrigger = options.valueOf(sendMsgThrottleTriggerOpt);
            this.sendMsgThrottleSleep = options.valueOf(sendMsgThrottleSleepOpt);
            this.xmrNode = options.valueOf(xmrNodeOpt);
            this.xmrNodeUsername = options.valueOf(xmrNodeUsernameOpt);
            this.xmrNodePassword = options.valueOf(xmrNodePasswordOpt);
            this.xmrNodes = options.valueOf(xmrNodesOpt);
            this.btczNodeHost = options.valueOf(btczNodeHostOpt);
            this.btczNetwork = options.valueOf(btczNetworkOpt).isEmpty()
                    ? defaultBtczNetwork(this.baseCurrencyNetwork)
                    : options.valueOf(btczNetworkOpt);
            this.btczNodePort = options.valueOf(btczNodePortOpt) == 0
                    ? (BTCZ_MAINNET.equals(this.btczNetwork) ? DEFAULT_BTCZ_MAINNET_RPC_PORT : DEFAULT_BTCZ_TESTNET_RPC_PORT)
                    : options.valueOf(btczNodePortOpt);
            this.btczNodeUsername = options.valueOf(btczNodeUsernameOpt);
            this.btczNodePassword = options.valueOf(btczNodePasswordOpt);
            this.btczRunNode = options.valueOf(btczRunNodeOpt);
            this.btczNodeBinary = options.valueOf(btczNodeBinaryOpt);
            this.btczNodePrune = options.valueOf(btczNodePruneOpt);
            this.btczNodeBootstrap = options.valueOf(btczNodeBootstrapOpt);
            this.btczNodeArgs = options.valueOf(btczNodeArgsOpt);
            this.btczFloatFundAddress = practice && options.valueOf(btczFloatFundAddressOpt).isEmpty() ? PRACTICE_FLOAT_FUND_ADDRESS : options.valueOf(btczFloatFundAddressOpt);
            this.btcFloatFundAddress = practice && options.valueOf(btcFloatFundAddressOpt).isEmpty() ? PRACTICE_BTC_FLOAT_FUND_ADDRESS : options.valueOf(btcFloatFundAddressOpt);
            this.ltcFloatFundAddress = practice && options.valueOf(ltcFloatFundAddressOpt).isEmpty() ? PRACTICE_LTC_FLOAT_FUND_ADDRESS : options.valueOf(ltcFloatFundAddressOpt);
            this.btcNodeHost = options.valueOf(btcNodeHostOpt);
            // practice mode's Bitcoin and Litecoin nodes are its own stand-ins, on this computer
            boolean practiceBtc = practice && options.valueOf(btcNodePasswordOpt).isEmpty();
            boolean practiceLtc = practice && options.valueOf(ltcNodePasswordOpt).isEmpty();
            this.btcNodePort = practiceBtc ? PRACTICE_BTC_NODE_PORT : options.valueOf(btcNodePortOpt) == 0 ? defaultSwapNodePort(this.btczNetwork, 8332, 18332, 18443) : options.valueOf(btcNodePortOpt);
            this.btcNodeUsername = practiceBtc ? PRACTICE_SWAP_NODE_PASSWORD : options.valueOf(btcNodeUsernameOpt);
            this.btcNodePassword = practiceBtc ? PRACTICE_SWAP_NODE_PASSWORD : options.valueOf(btcNodePasswordOpt);
            this.btcNodeWallet = options.valueOf(btcNodeWalletOpt);
            this.btcRunNode = !practice && options.valueOf(btcRunNodeOpt); // practice mode has its own stand-in nodes
            this.startMinimized = options.valueOf(startMinimizedOpt);
            String alertUrl = options.valueOf(tradeAlertServiceUrlOpt);
            this.tradeAlertServiceUrl = alertUrl.endsWith("/") ? alertUrl : alertUrl + "/";
            this.btcNodeBinary = options.valueOf(btcNodeBinaryOpt);
            this.btcNodeArgs = options.valueOf(btcNodeArgsOpt);
            this.ltcNodeHost = options.valueOf(ltcNodeHostOpt);
            this.ltcNodePort = practiceLtc ? PRACTICE_LTC_NODE_PORT : options.valueOf(ltcNodePortOpt) == 0 ? defaultSwapNodePort(this.btczNetwork, 9332, 19332, 19443) : options.valueOf(ltcNodePortOpt);
            this.ltcNodeUsername = practiceLtc ? PRACTICE_SWAP_NODE_PASSWORD : options.valueOf(ltcNodeUsernameOpt);
            this.ltcNodePassword = practiceLtc ? PRACTICE_SWAP_NODE_PASSWORD : options.valueOf(ltcNodePasswordOpt);
            this.ltcNodeWallet = options.valueOf(ltcNodeWalletOpt);
            this.ltcRunNode = !practice && options.valueOf(ltcRunNodeOpt);
            this.ltcNodeBinary = options.valueOf(ltcNodeBinaryOpt);
            this.ltcNodeArgs = options.valueOf(ltcNodeArgsOpt);
            this.btcSwapNode = options.valueOf(btcSwapNodeOpt);
            this.ltcSwapNode = options.valueOf(ltcSwapNodeOpt);
            this.btcPublicServers = !practice && options.valueOf(btcPublicServersOpt); // practice mode has its own stand-in nodes
            this.btcElectrumServers = options.valueOf(btcElectrumServersOpt);
            this.ltcPublicServers = !practice && options.valueOf(ltcPublicServersOpt);
            this.ltcElectrumServers = options.valueOf(ltcElectrumServersOpt);
            this.useNativeXmrWallet = options.valueOf(useNativeXmrWalletOpt);
            this.useNativeXmrWalletOptionSetExplicitly = options.has(useNativeXmrWalletOpt);
            this.xmrStreamIsolation = options.valueOf(xmrStreamIsolationOpt);
            this.useTorForXmr = (UseTorForXmr) options.valueOf(useTorForXmrOpt);
            this.useTorForXmrOptionSetExplicitly = options.has(useTorForXmrOpt);
            this.socks5DiscoverMode = options.valueOf(socks5DiscoverModeOpt);
            this.useAllProvidedNodes = options.valueOf(useAllProvidedNodesOpt);
            this.userAgent = options.valueOf(userAgentOpt);
            this.numConnectionsForBtc = options.valueOf(numConnectionsForBtcOpt);

            this.apiPassword = options.valueOf(apiPasswordOpt);
            this.apiPort = options.valueOf(apiPortOpt);
            this.apiBindAddress = options.valueOf(apiBindAddressOpt);
            this.apiHiddenService = options.valueOf(apiHiddenServiceOpt);
            this.apiHiddenServiceBeforeLogin = options.valueOf(apiHiddenServiceBeforeLoginOpt);
            this.apiHiddenServicePort = options.has(apiHiddenServicePortOpt) ? options.valueOf(apiHiddenServicePortOpt) : apiPort;
            this.preventPeriodicShutdownAtSeedNode = options.valueOf(preventPeriodicShutdownAtSeedNodeOpt);
            this.republishMailboxEntries = options.valueOf(republishMailboxEntriesOpt);
            this.bypassMempoolValidation = options.valueOf(bypassMempoolValidationOpt);
            this.passwordRequired = options.valueOf(passwordRequiredOpt);
            this.updateXmrBinaries = options.valueOf(updateXmrBinariesOpt);
            this.xmrBlockchainPath = options.valueOf(xmrBlockchainPathOpt);
            this.disableRateLimits = options.valueOf(disableRateLimits);
        } catch (OptionException ex) {
            throw new ConfigException("problem parsing option '%s': %s",
                    ex.options().get(0),
                    ex.getCause() != null ?
                            ex.getCause().getMessage() :
                            ex.getMessage());
        }

        if (!BTCZ_MAINNET.equals(btczNetwork) && !BTCZ_TESTNET.equals(btczNetwork) && !BTCZ_REGTEST.equals(btczNetwork))
            throw new ConfigException("The '%s' option must be %s, %s or %s, not '%s'", BTCZ_NETWORK, BTCZ_MAINNET, BTCZ_TESTNET, BTCZ_REGTEST, btczNetwork);
        if (btczNodePrune != 0 && btczNodePrune < 550)
            throw new ConfigException("The '%s' option must be 0 or at least 550, not %d", BTCZ_NODE_PRUNE, btczNodePrune);

        // keep real coins and test coins apart: a mainnet app only talks to a mainnet node, and vice versa
        if (baseCurrencyNetwork.isMainnet() != BTCZ_MAINNET.equals(btczNetwork))
            throw new ConfigException("The '%s' option is '%s' but the '%s' option is '%s'; mainnet and test networks cannot be mixed",
                    BTCZ_NETWORK, btczNetwork, BASE_CURRENCY_NETWORK, baseCurrencyNetwork);

        // a BitcoinZ network uses its own BitcoinZ chain: mainnet, testnet or regtest
        if (!baseCurrencyNetwork.isMonero() && !defaultBtczNetwork(baseCurrencyNetwork).equals(btczNetwork))
            throw new ConfigException("The '%s' option is '%s' but %s uses the BitcoinZ %s",
                    BTCZ_NETWORK, btczNetwork, baseCurrencyNetwork, defaultBtczNetwork(baseCurrencyNetwork));

        if (btczNodeHost.isBlank())
            throw new ConfigException("The '%s' option must not be empty", BTCZ_NODE_HOST);

        if (btczNodePort < 1 || btczNodePort > 65535)
            throw new ConfigException("The '%s' option must be a port between 1 and 65535", BTCZ_NODE_PORT);

        if (hiddenServiceKeyFile != null && hiddenServiceAddress.isEmpty())
            throw new ConfigException("The '%s' option requires '%s'", HIDDEN_SERVICE_KEY_FILE, HIDDEN_SERVICE_ADDRESS);

        if (hiddenServiceKeyFile == null && !hiddenServiceAddress.isEmpty())
            throw new ConfigException("The '%s' option requires '%s'", HIDDEN_SERVICE_ADDRESS, HIDDEN_SERVICE_KEY_FILE);

        if (apiHiddenServiceBeforeLogin && !apiHiddenService)
            throw new ConfigException("The '%s' option requires '%s'", API_HIDDEN_SERVICE_BEFORE_LOGIN, API_HIDDEN_SERVICE);

        if (apiHiddenService) {
            if (useLocalhostForP2P || !hiddenServiceAddress.isEmpty())
                throw new ConfigException("The '%s' option requires Haveno to use its own or a running Tor", API_HIDDEN_SERVICE);
            if (apiPassword.length() < 8)
                throw new ConfigException("The '%s' option requires an '%s' of at least 8 characters", API_HIDDEN_SERVICE, API_PASSWORD);
            if (apiHiddenServicePort < 1 || apiHiddenServicePort > 65535)
                throw new ConfigException("The '%s' option must be a port between 1 and 65535", API_HIDDEN_SERVICE_PORT);
            if (!acceptsHiddenServiceForwarding(apiBindAddress))
                throw new ConfigException("The '%s' option forwards to 127.0.0.1, so '%s' must be 127.0.0.1 or a wildcard address", API_HIDDEN_SERVICE, API_BIND_ADDRESS);
        }

        // Create all appDataDir subdirectories and assign to their respective properties
        File xmrNetworkDir = mkdir(appDataDir, baseCurrencyNetwork.name().toLowerCase(Locale.ROOT));
        this.keyStorageDir = mkdir(xmrNetworkDir, "keys");
        this.storageDir = mkdir(xmrNetworkDir, "db");
        this.torDir = mkdir(xmrNetworkDir, "tor");
        this.walletDir = mkdir(xmrNetworkDir, "wallet");

        // Assign values to special-case static fields
        APP_DATA_DIR_VALUE = appDataDir;
        BASE_CURRENCY_NETWORK_VALUE = baseCurrencyNetwork;
    }

    // the RPC port a swap coin's node uses by default on the given BitcoinZ network
    /**
     * The RPC port a Bitcoin (BTC) or Litecoin (LTC) node uses by default on the chain matching
     * the BitcoinZ network.
     */
    public static int defaultSwapNodePort(String btczNetwork, String coin) {
        return "LTC".equals(coin) ? defaultSwapNodePort(btczNetwork, 9332, 19332, 19443) : defaultSwapNodePort(btczNetwork, 8332, 18332, 18443);
    }

    private static int defaultSwapNodePort(String btczNetwork, int mainnetPort, int testnetPort, int regtestPort) {
        if (BTCZ_MAINNET.equals(btczNetwork)) return mainnetPort;
        if (BTCZ_TESTNET.equals(btczNetwork)) return testnetPort;
        return regtestPort;
    }

    private static String defaultBtczNetwork(BaseCurrencyNetwork baseCurrencyNetwork) {
        if (baseCurrencyNetwork.isMainnet()) return BTCZ_MAINNET;
        if (baseCurrencyNetwork.isStagenet()) return BTCZ_TESTNET;
        return BTCZ_REGTEST;
    }

    private static File absoluteConfigFile(File parentDir, String relativeConfigFilePath) {
        return new File(parentDir, relativeConfigFilePath);
    }

    private Optional<OptionSet> parseOptionsFrom(File configFile, OptionSpec<?>[] disallowedOpts) {
        if (!configFile.exists()) {
            if (!configFile.equals(absoluteConfigFile(appDataDir, DEFAULT_CONFIG_FILE_NAME)))
                throw new ConfigException("The specified config file '%s' does not exist.", configFile);
            return Optional.empty();
        }

        ConfigFileReader configFileReader = new ConfigFileReader(configFile);
        String[] optionLines = configFileReader.getOptionLines().stream()
                .map(o -> "--" + o) // prepend dashes expected by jopt parser below
                .collect(toList())
                .toArray(new String[]{});

        OptionSet configFileOpts = parser.parse(optionLines);
        for (OptionSpec<?> disallowedOpt : disallowedOpts)
            if (configFileOpts.has(disallowedOpt))
                throw new ConfigException("The '%s' option is disallowed in config files",
                        disallowedOpt.options().get(0));

        return Optional.of(configFileOpts);
    }

    public void printHelp(OutputStream sink, HelpFormatter formatter) {
        try {
            parser.formatHelpWith(formatter);
            parser.printHelpOn(sink);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }


    // == STATIC UTILS ===================================================================

    private static String randomAppName() {
        try {
            File file = Files.createTempFile("Haveno", "Temp").toFile();
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            return file.toPath().getFileName().toString();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static File tempUserDataDir() {
        try {
            return Files.createTempDirectory("HavenoTempUserData").toFile();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /**
     * Creates {@value APP_DATA_DIR} including any nonexistent parent directories. Does
     * nothing if the directory already exists.
     * @return the given directory, now guaranteed to exist
     */
    private static File mkAppDataDir(File dir) {
        if (!dir.exists()) {
            try {
                Files.createDirectories(dir.toPath());
            } catch (IOException ex) {
                throw new UncheckedIOException(format("Application data directory '%s' could not be created", dir), ex);
            }
        }
        return dir;
    }

    // whether a bind address accepts the 127.0.0.1 connections the API hidden service forwards
    private static boolean acceptsHiddenServiceForwarding(String address) {
        try {
            InetAddress inetAddress = InetAddress.getByName(address);
            return inetAddress.isAnyLocalAddress() || inetAddress.equals(InetAddress.getByName("127.0.0.1"));
        } catch (UnknownHostException e) {
            return false;
        }
    }

    /**
     * Creates child directory assuming parent directories already exist. Does nothing if
     * the directory already exists.
     * @return the child directory, now guaranteed to exist
     */
    private static File mkdir(File parent, String child) {
        File dir = new File(parent, child);
        if (!dir.exists()) {
            try {
                Files.createDirectory(dir.toPath());
            } catch (IOException ex) {
                throw new UncheckedIOException(format("Directory '%s' could not be created", dir), ex);
            }
        }
        return dir;
    }


    // == STATIC ACCESSORS ======================================================================

    /**
     * Static accessor that returns the same value as the non-static
     * {@link #appDataDir} property. For use only in the {@code Overlay} class, where
     * because of its large number of subclasses, injecting the Guice-managed
     * {@link Config} class is not worth the effort. {@link #appDataDir} should be
     * favored in all other cases.
     * @throws NullPointerException if the static value has not yet been assigned, i.e. if
     * the Guice-managed {@link Config} class has not yet been instantiated elsewhere.
     * This should never be the case, as Guice wiring always happens before any
     * {@code Overlay} class is instantiated.
     */
    public static File appDataDir() {
        return checkNotNull(APP_DATA_DIR_VALUE, "The static appDataDir has not yet " +
                "been assigned. A Config instance must be instantiated (usually by " +
                "Guice) before calling this method.");
    }

    /**
     * Static accessor that returns either the default base currency network value of
     * {@link BaseCurrencyNetwork#XMR_MAINNET} or the value assigned via the
     * {@value BASE_CURRENCY_NETWORK} option. The non-static
     * {@link #baseCurrencyNetwork} property should be favored whenever possible and
     * this static accessor should be used only in code locations where it is infeasible
     * or too cumbersome to inject the normal Guice-managed singleton {@link Config}
     * instance.
     */
    public static BaseCurrencyNetwork baseCurrencyNetwork() {
        return BASE_CURRENCY_NETWORK_VALUE;
    }

    /**
     * Static accessor that returns the value of
     * {@code baseCurrencyNetwork().getParameters()} for convenience and to avoid violating
     * the <a href="https://en.wikipedia.org/wiki/Law_of_Demeter">Law of Demeter</a>. The
     * non-static {@link #baseCurrencyNetwork} property should be favored whenever
     * possible.
     * @see #baseCurrencyNetwork()
     */
    public static NetworkParameters baseCurrencyNetworkParameters() {
        return BASE_CURRENCY_NETWORK_VALUE.getParameters();
    }
}
