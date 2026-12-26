package haveno.common.config;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static haveno.common.config.Config.API_BIND_ADDRESS;
import static haveno.common.config.Config.API_HIDDEN_SERVICE;
import static haveno.common.config.Config.API_HIDDEN_SERVICE_BEFORE_LOGIN;
import static haveno.common.config.Config.API_HIDDEN_SERVICE_PORT;
import static haveno.common.config.Config.API_PASSWORD;
import static haveno.common.config.Config.API_PORT;
import static haveno.common.config.Config.APP_DATA_DIR;
import static haveno.common.config.Config.APP_NAME;
import static haveno.common.config.Config.BASE_CURRENCY_NETWORK;
import static haveno.common.config.Config.BANNED_XMR_NODES;
import static haveno.common.config.Config.BTCZ_NETWORK;
import static haveno.common.config.Config.BTCZ_NODE_ARGS;
import static haveno.common.config.Config.BTCZ_NODE_BINARY;
import static haveno.common.config.Config.BTCZ_NODE_HOST;
import static haveno.common.config.Config.BTC_NODE_HOST;
import static haveno.common.config.Config.BTC_NODE_PASSWORD;
import static haveno.common.config.Config.BTC_NODE_PORT;
import static haveno.common.config.Config.BTC_NODE_USERNAME;
import static haveno.common.config.Config.LTC_NODE_HOST;
import static haveno.common.config.Config.LTC_NODE_PASSWORD;
import static haveno.common.config.Config.LTC_NODE_PORT;
import static haveno.common.config.Config.LTC_NODE_USERNAME;
import static haveno.common.config.Config.BTCZ_NODE_PASSWORD;
import static haveno.common.config.Config.BTCZ_NODE_PORT;
import static haveno.common.config.Config.BTCZ_NODE_PRUNE;
import static haveno.common.config.Config.BTCZ_NODE_USERNAME;
import static haveno.common.config.Config.BTCZ_RUN_NODE;
import static haveno.common.config.Config.PRACTICE;
import static haveno.common.config.Config.CONFIG_FILE;
import static haveno.common.config.Config.DEFAULT_CONFIG_FILE_NAME;
import static haveno.common.config.Config.HELP;
import static haveno.common.config.Config.HIDDEN_SERVICE_ADDRESS;
import static haveno.common.config.Config.HIDDEN_SERVICE_KEY_FILE;
import static haveno.common.config.Config.TORRC_FILE;
import static haveno.common.config.Config.USER_DATA_DIR;
import static haveno.common.config.Config.USE_LOCALHOST_FOR_P2P;
import static java.io.File.createTempFile;
import static java.lang.String.format;
import static java.lang.System.getProperty;
import static java.nio.file.Files.createTempDirectory;
import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ConfigTests {

    // Note: "DataDirProperties" in the test method names below represent the group of
    // configuration options that influence the location of a Haveno node's data directory.
    // These options include appName, userDataDir, appDataDir and configFile

    @Test
    public void whenNoArgCtorIsCalled_thenDefaultAppNameIsSetToTempValue() {
        Config config = new Config();
        String defaultAppName = config.defaultAppName;
        String regex = "Haveno\\d{2,}Temp";
        assertTrue(defaultAppName.matches(regex),
                format("Temp app name '%s' failed to match '%s'", defaultAppName, regex));
    }

    @Test
    public void whenAppNameOptionIsSet_thenAppNamePropertyDiffersFromDefaultAppNameProperty() {
        Config config = configWithOpts(opt(APP_NAME, "My-Haveno"));
        assertThat(config.appName, equalTo("My-Haveno"));
        assertThat(config.appName, not(equalTo(config.defaultAppName)));
    }

    @Test
    public void whenNoOptionsAreSet_thenDataDirPropertiesEqualDefaultValues() {
        Config config = new Config();
        assertThat(config.appName, equalTo(config.defaultAppName));
        assertThat(config.userDataDir, equalTo(config.defaultUserDataDir));
        assertThat(config.appDataDir, equalTo(config.defaultAppDataDir));
        assertThat(config.configFile, equalTo(config.defaultConfigFile));
    }

    @Test
    public void whenAppNameOptionIsSet_thenDataDirPropertiesReflectItsValue() {
        Config config = configWithOpts(opt(APP_NAME, "My-Haveno"));
        assertThat(config.appName, equalTo("My-Haveno"));
        assertThat(config.userDataDir, equalTo(config.defaultUserDataDir));
        assertThat(config.appDataDir, equalTo(new File(config.userDataDir, "My-Haveno")));
        assertThat(config.configFile, equalTo(new File(config.appDataDir, DEFAULT_CONFIG_FILE_NAME)));
    }

    @Test
    public void whenAppDataDirOptionIsSet_thenDataDirPropertiesReflectItsValue() throws IOException {
        File appDataDir = createTempDirectory("myapp").toFile();
        Config config = configWithOpts(opt(APP_DATA_DIR, appDataDir));
        assertThat(config.appName, equalTo(config.defaultAppName));
        assertThat(config.userDataDir, equalTo(config.defaultUserDataDir));
        assertThat(config.appDataDir, equalTo(appDataDir));
        assertThat(config.configFile, equalTo(new File(config.appDataDir, DEFAULT_CONFIG_FILE_NAME)));
    }

    @Test
    public void whenUserDataDirOptionIsSet_thenDataDirPropertiesReflectItsValue() throws IOException {
        File userDataDir = createTempDirectory("myuserdata").toFile();
        Config config = configWithOpts(opt(USER_DATA_DIR, userDataDir));
        assertThat(config.appName, equalTo(config.defaultAppName));
        assertThat(config.userDataDir, equalTo(userDataDir));
        assertThat(config.appDataDir, equalTo(new File(userDataDir, config.defaultAppName)));
        assertThat(config.configFile, equalTo(new File(config.appDataDir, DEFAULT_CONFIG_FILE_NAME)));
    }

    @Test
    public void whenAppNameAndAppDataDirOptionsAreSet_thenDataDirPropertiesReflectTheirValues() throws IOException {
        File appDataDir = createTempDirectory("myapp").toFile();
        Config config = configWithOpts(opt(APP_NAME, "My-Haveno"), opt(APP_DATA_DIR, appDataDir));
        assertThat(config.appName, equalTo("My-Haveno"));
        assertThat(config.userDataDir, equalTo(config.defaultUserDataDir));
        assertThat(config.appDataDir, equalTo(appDataDir));
        assertThat(config.configFile, equalTo(new File(config.appDataDir, DEFAULT_CONFIG_FILE_NAME)));
    }

    @Test
    public void whenOptionIsSetAtCommandLineAndInConfigFile_thenCommandLineValueTakesPrecedence() throws IOException {
        File configFile = createTempFile("haveno", "properties");
        try (PrintWriter writer = new PrintWriter(configFile)) {
            writer.println(new ConfigFileOption(APP_NAME, "Haveno-configFileValue"));
        }
        Config config = configWithOpts(opt(APP_NAME, "Haveno-commandLineValue"));
        assertThat(config.appName, equalTo("Haveno-commandLineValue"));
    }

    @Test
    public void whenUnrecognizedOptionIsSet_thenConfigExceptionIsThrown() {
        Exception exception = assertThrows(ConfigException.class, () -> configWithOpts(opt("bogus")));

        String expectedMessage = "problem parsing option 'bogus': bogus is not a recognized option";
        String actualMessage = exception.getMessage();

        assertTrue(actualMessage.contains(expectedMessage));
    }

    @Test
    public void whenUnrecognizedOptionIsSetInConfigFile_thenNoExceptionIsThrown() throws IOException {
        File configFile = createTempFile("haveno", "properties");
        try (PrintWriter writer = new PrintWriter(configFile)) {
            writer.println(new ConfigFileOption("bogusOption", "bogusValue"));
            writer.println(new ConfigFileOption(APP_NAME, "HavenoTest"));
        }
        Config config = configWithOpts(opt(CONFIG_FILE, configFile.getAbsolutePath()));
        assertThat(config.appName, equalTo("HavenoTest"));
    }

    @Test
    public void whenOptionFileArgumentDoesNotExist_thenConfigExceptionIsThrown() {
        String filepath = getProperty("os.name").startsWith("Windows") ? "C:\\does\\not\\exist" : "/does/not/exist";
        Exception exception = assertThrows(ConfigException.class, () -> configWithOpts(opt(TORRC_FILE, filepath)));

        String expectedMessage = format("problem parsing option 'torrcFile': File [%s] does not exist", filepath);
        String actualMessage = exception.getMessage();

        assertTrue(actualMessage.contains(expectedMessage));
    }

    @Test
    public void whenConfigFileOptionIsSetToNonExistentFile_thenConfigExceptionIsThrown() {
        String filepath = getProperty("os.name").startsWith("Windows") ? "C:\\no\\such\\haveno.properties" : "/no/such/haveno.properties";
        Exception exception = assertThrows(ConfigException.class, () -> configWithOpts(opt(CONFIG_FILE, filepath)));

        String expectedMessage = format("The specified config file '%s' does not exist", filepath);
        String actualMessage = exception.getMessage();

        assertTrue(actualMessage.contains(expectedMessage));
    }

    @Test
    public void whenConfigFileOptionIsSetInConfigFile_thenConfigExceptionIsThrown() throws IOException {
        File configFile = createTempFile("haveno", "properties");
        try (PrintWriter writer = new PrintWriter(configFile)) {
            writer.println(new ConfigFileOption(CONFIG_FILE, "/tmp/other.haveno.properties"));
        }
        Exception exception = assertThrows(ConfigException.class, () -> configWithOpts(opt(CONFIG_FILE, configFile.getAbsolutePath())));

        String expectedMessage = format("The '%s' option is disallowed in config files", CONFIG_FILE);
        String actualMessage = exception.getMessage();

        assertTrue(actualMessage.contains(expectedMessage));
    }

    @Test
    public void whenConfigFileOptionIsSetToExistingFile_thenConfigFilePropertyReflectsItsValue() throws IOException {
        File configFile = createTempFile("haveno", "properties");
        Config config = configWithOpts(opt(CONFIG_FILE, configFile.getAbsolutePath()));
        assertThat(config.configFile, equalTo(configFile));
    }

    @Test
    public void whenConfigFileOptionIsSetToRelativePath_thenThePathIsPrefixedByAppDataDir() throws IOException {
        File configFile = Files.createTempFile("my-haveno", ".properties").toFile();
        File appDataDir = configFile.getParentFile();
        String relativeConfigFilePath = configFile.getName();
        Config config = configWithOpts(opt(APP_DATA_DIR, appDataDir), opt(CONFIG_FILE, relativeConfigFilePath));
        assertThat(config.configFile, equalTo(configFile));
    }

    @Test
    public void whenAppNameIsSetInConfigFile_thenDataDirPropertiesReflectItsValue() throws IOException {
        File configFile = createTempFile("haveno", "properties");
        try (PrintWriter writer = new PrintWriter(configFile)) {
            writer.println(new ConfigFileOption(APP_NAME, "My-Haveno"));
        }
        Config config = configWithOpts(opt(CONFIG_FILE, configFile.getAbsolutePath()));
        assertThat(config.appName, equalTo("My-Haveno"));
        assertThat(config.userDataDir, equalTo(config.defaultUserDataDir));
        assertThat(config.appDataDir, equalTo(new File(config.userDataDir, config.appName)));
        assertThat(config.configFile, equalTo(configFile));
    }

    @Test
    public void whenBannedXmrNodesOptionIsSet_thenBannedXmrNodesPropertyReturnsItsValue() {
        Config config = configWithOpts(opt(BANNED_XMR_NODES, "foo.onion:8333,bar.onion:8333"));
        assertThat(config.bannedXmrNodes, contains("foo.onion:8333", "bar.onion:8333"));
    }

    @Test
    public void whenHelpOptionIsSet_thenIsHelpRequestedIsTrue() {
        assertFalse(new Config().helpRequested);
        assertTrue(configWithOpts(opt(HELP)).helpRequested);
    }

    @Test
    public void whenConfigIsConstructed_thenNoConsoleOutputSideEffectsShouldOccur() {
        PrintStream outOrig = System.out;
        PrintStream errOrig = System.err;
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        try (PrintStream outTest = new PrintStream(outBytes);
             PrintStream errTest = new PrintStream(errBytes)) {
            System.setOut(outTest);
            System.setErr(errTest);
            new Config();
            assertThat(outBytes.toString(), is(emptyString()));
            assertThat(errBytes.toString(), is(emptyString()));
        } finally {
            System.setOut(outOrig);
            System.setErr(errOrig);
        }
    }

    @Test
    public void whenConfigIsConstructed_thenAppDataDirAndSubdirsAreCreated() {
        Config config = new Config();
        assertTrue(config.appDataDir.exists());
        assertTrue(config.keyStorageDir.exists());
        assertTrue(config.storageDir.exists());
        assertTrue(config.torDir.exists());
        assertTrue(config.walletDir.exists());
    }

    @Test
    public void whenDefaultLocaleIsTurkish_thenMainnetDirHasNoDotlessI() throws IOException {
        Locale defaultLocale = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        try {
            Config config = configWithOpts(opt(APP_DATA_DIR, createTempDirectory("myapp")));
            assertEquals("xmr_mainnet", config.storageDir.getParentFile().getName());
        } finally {
            Locale.setDefault(defaultLocale);
        }
    }

    @Test
    public void whenDefaultLocaleIsTurkish_thenLowerCaseNetworkIsAccepted() throws IOException {
        Locale defaultLocale = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        try {
            Config config = configWithOpts(opt(APP_DATA_DIR, createTempDirectory("myapp")), opt(BASE_CURRENCY_NETWORK, "xmr_mainnet"));
            assertEquals(BaseCurrencyNetwork.XMR_MAINNET, config.baseCurrencyNetwork);
            assertEquals("xmr_mainnet", config.storageDir.getParentFile().getName());
        } finally {
            Locale.setDefault(defaultLocale);
        }
    }

    @Test
    public void whenAppDataDirCannotBeCreatedThenUncheckedIoExceptionIsThrown() {
        // set a userDataDir that is actually a file so appDataDir cannot be created
        Exception exception = assertThrows(UncheckedIOException.class, () -> {
            File aFile = Files.createTempFile("A", "File").toFile();
            configWithOpts(opt(USER_DATA_DIR, aFile));
        });

        String expectedMessage = "could not be created";
        String actualMessage = exception.getMessage();

        assertTrue(actualMessage.contains(expectedMessage));
    }

    @Test
    public void whenAppDataDirIsSymbolicLink_thenAppDataDirCreationIsNoOp() throws IOException {
        Path parentDir = createTempDirectory("parent");
        Path targetDir = parentDir.resolve("target");
        Path symlink = parentDir.resolve("symlink");
        Files.createDirectory(targetDir);
        try {
            Files.createSymbolicLink(symlink, targetDir);
        } catch (Throwable ex) {
            // An error occurred trying to create a symbolic link, likely because the
            // operating system (e.g. Windows) does not support it, so we abort the test.
            return;
        }
        configWithOpts(opt(APP_DATA_DIR, symlink));
    }


    @Test
    public void whenApiHiddenServicePortOptionIsNotSet_thenItDefaultsToApiPort() {
        Config config = configWithOpts(opt(API_HIDDEN_SERVICE, true), opt(API_PASSWORD, "12345678"), opt(API_PORT, 3201));
        assertEquals(3201, config.apiHiddenServicePort);
        config = configWithOpts(opt(API_HIDDEN_SERVICE, true), opt(API_PASSWORD, "12345678"), opt(API_PORT, 3201), opt(API_HIDDEN_SERVICE_PORT, 2134));
        assertEquals(2134, config.apiHiddenServicePort);
    }

    @Test
    public void whenHiddenServiceAddressIsSet_thenHiddenServiceKeyFileMustBeSet() throws IOException {
        File keyFile = File.createTempFile("hs_ed25519_secret_key", null);
        keyFile.deleteOnExit();
        assertNull(configWithOpts().hiddenServiceKeyFile);
        assertEquals(keyFile, configWithOpts(opt(HIDDEN_SERVICE_ADDRESS, "static.onion"), opt(HIDDEN_SERVICE_KEY_FILE, keyFile)).hiddenServiceKeyFile);
        assertEquals("static.onion", configWithOpts(opt(HIDDEN_SERVICE_ADDRESS, "STATIC.onion"), opt(HIDDEN_SERVICE_KEY_FILE, keyFile)).hiddenServiceAddress);
        assertThrows(ConfigException.class, () -> configWithOpts(opt(HIDDEN_SERVICE_ADDRESS, "static.onion")));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(HIDDEN_SERVICE_KEY_FILE, keyFile)));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(HIDDEN_SERVICE_ADDRESS, "static.onion"), opt(HIDDEN_SERVICE_KEY_FILE, new File(keyFile + ".missing"))));
    }

    @Test
    public void whenApiHiddenServiceBeforeLoginIsSet_thenHiddenServiceMustBeEnabled() {
        assertFalse(configWithOpts(opt(API_HIDDEN_SERVICE, true), opt(API_PASSWORD, "12345678")).apiHiddenServiceBeforeLogin);
        assertTrue(configWithOpts(opt(API_HIDDEN_SERVICE, true), opt(API_PASSWORD, "12345678"),
                opt(API_HIDDEN_SERVICE_BEFORE_LOGIN, true)).apiHiddenServiceBeforeLogin);
        assertThrows(ConfigException.class, () -> configWithOpts(opt(API_HIDDEN_SERVICE_BEFORE_LOGIN, true)));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(API_HIDDEN_SERVICE, false),
                opt(API_HIDDEN_SERVICE_BEFORE_LOGIN, true)));
    }

    @Test
    public void whenApiHiddenServiceIsSet_thenApiBindAddressMustAcceptForwardedConnections() {
        assertEquals("0.0.0.0", configWithOpts(opt(API_HIDDEN_SERVICE, true), opt(API_PASSWORD, "12345678"),
                opt(API_BIND_ADDRESS, "0.0.0.0")).apiBindAddress);
        for (String address : new String[]{"192.0.2.1", "::1", "127.0.0.2"}) {
            assertThrows(ConfigException.class, () -> configWithOpts(opt(API_HIDDEN_SERVICE, true), opt(API_PASSWORD, "12345678"),
                    opt(API_BIND_ADDRESS, address)));
        }
    }

    @Test
    public void whenApiHiddenServiceOptionIsSet_thenShortPasswordAndLocalhostP2PAreRejected() {
        assertThrows(ConfigException.class, () -> configWithOpts(opt(API_HIDDEN_SERVICE, true), opt(API_PASSWORD, "1234567")));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(API_HIDDEN_SERVICE, true), opt(API_PASSWORD, "12345678"), opt(API_HIDDEN_SERVICE_PORT, 65536)));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(API_HIDDEN_SERVICE, true), opt(API_PASSWORD, "12345678"),
                opt(BASE_CURRENCY_NETWORK, "XMR_STAGENET"), opt(USE_LOCALHOST_FOR_P2P, true)));
    }

    @Test
    public void whenNoBtczOptionsAreSet_thenBtczNodeDefaultsMatchTheBaseCurrencyNetwork() {
        Config mainnet = new Config();
        assertEquals("127.0.0.1", mainnet.btczNodeHost);
        assertEquals("mainnet", mainnet.btczNetwork);
        assertEquals(1979, mainnet.btczNodePort);
        assertEquals("", mainnet.btczNodeUsername);
        assertEquals("", mainnet.btczNodePassword);

        Config stagenet = configWithOpts(opt(BASE_CURRENCY_NETWORK, "XMR_STAGENET"));
        assertEquals("testnet", stagenet.btczNetwork);
        assertEquals(11979, stagenet.btczNodePort);

        Config local = configWithOpts(opt(BASE_CURRENCY_NETWORK, "XMR_LOCAL"));
        assertEquals("regtest", local.btczNetwork);
        assertEquals(11979, local.btczNodePort);
    }

    @Test
    public void whenBtczOptionsAreSet_thenBtczNodePropertiesReflectTheirValues() {
        Config config = configWithOpts(opt(BASE_CURRENCY_NETWORK, "XMR_STAGENET"), opt(BTCZ_NETWORK, "regtest"),
                opt(BTCZ_NODE_HOST, "192.0.2.5"), opt(BTCZ_NODE_PORT, 12001),
                opt(BTCZ_NODE_USERNAME, "user"), opt(BTCZ_NODE_PASSWORD, "secret"));
        assertEquals("regtest", config.btczNetwork);
        assertEquals("192.0.2.5", config.btczNodeHost);
        assertEquals(12001, config.btczNodePort);
        assertEquals("user", config.btczNodeUsername);
        assertEquals("secret", config.btczNodePassword);
    }

    @Test
    public void whenNoManagedNodeOptionsAreSet_thenTheAppRunsTheBundledNodeWithoutPruning() {
        Config config = new Config();
        assertTrue(config.btczRunNode);
        assertEquals("", config.btczNodeBinary);
        assertEquals(0, config.btczNodePrune);
        assertEquals("", config.btczNodeArgs);
    }

    @Test
    public void whenManagedNodeOptionsAreSet_thenTheyAreUsedAndTooSmallPruningIsRefused() {
        Config config = configWithOpts(opt(BTCZ_RUN_NODE, false), opt(BTCZ_NODE_BINARY, "/opt/bitcoinzd"),
                opt(BTCZ_NODE_PRUNE, 2000), opt(BTCZ_NODE_ARGS, "addnode=127.0.0.1:13001"));
        assertFalse(config.btczRunNode);
        assertEquals("/opt/bitcoinzd", config.btczNodeBinary);
        assertEquals(2000, config.btczNodePrune);
        assertEquals("addnode=127.0.0.1:13001", config.btczNodeArgs);

        // bitcoinzd keeps at least 550 MB when pruning
        Exception exception = assertThrows(ConfigException.class, () -> configWithOpts(opt(BTCZ_NODE_PRUNE, 100)));
        assertThat(exception.getMessage(), containsString("at least 550"));
    }

    @Test
    public void whenPracticeIsSet_thenTheAppUsesItsOwnFolderAndThePracticeNetworkOnThisComputer() throws IOException {
        Config config = configWithOpts(opt(PRACTICE, true));
        assertTrue(config.practice);
        assertEquals(config.defaultAppName + Config.PRACTICE_APP_NAME_SUFFIX, config.appName);
        assertEquals(config.appName, config.appDataDir.getName());
        assertEquals(BaseCurrencyNetwork.BTCZ_LOCAL, config.baseCurrencyNetwork);
        assertEquals("regtest", config.btczNetwork);
        assertTrue(config.useLocalhostForP2P);
        assertTrue(config.useDevPrivilegeKeys);
        assertEquals(Config.PRACTICE_NODE_PORT, config.nodePort);
        assertEquals(List.of("localhost:" + Config.PRACTICE_SEED_NODE_PORT), config.seedNodes);
        assertEquals(List.of("http://127.0.0.1:" + Config.PRACTICE_PRICE_PORT + "/"), config.providers);
        assertEquals(Config.PRACTICE_FLOAT_FUND_ADDRESS, config.btczFloatFundAddress);

        // a name or folder given for practice still gets practice's own folder, so starting over never empties the real one
        Config named = configWithOpts(opt(PRACTICE, true), opt(APP_NAME, "ExchangeZ"));
        assertEquals("ExchangeZ" + Config.PRACTICE_APP_NAME_SUFFIX, named.appDataDir.getName());
        Config inFolder = configWithOpts(opt(PRACTICE, true), opt(APP_DATA_DIR, new File(createTempDirectory("exchangez-practice").toFile(), "ExchangeZ").getAbsolutePath()));
        assertEquals("ExchangeZ" + Config.PRACTICE_APP_NAME_SUFFIX, inFolder.appDataDir.getName());

        Config real = new Config();
        assertFalse(real.practice);
        assertEquals(real.defaultAppName, real.appName);
        assertEquals(9999, real.nodePort);
        assertEquals("", real.btczFloatFundAddress);
    }

    @Test
    public void whenNoSwapNodeOptionsAreSet_thenSwapNodePortsFollowTheBtczNetwork() {
        Config mainnet = new Config();
        assertEquals(8332, mainnet.btcNodePort);
        assertEquals(9332, mainnet.ltcNodePort);
        assertEquals("", mainnet.btcNodePassword);
        assertEquals("", mainnet.ltcNodePassword);

        Config stagenet = configWithOpts(opt(BASE_CURRENCY_NETWORK, "XMR_STAGENET"));
        assertEquals(18332, stagenet.btcNodePort);
        assertEquals(19332, stagenet.ltcNodePort);

        Config local = configWithOpts(opt(BASE_CURRENCY_NETWORK, "XMR_LOCAL"));
        assertEquals("127.0.0.1", local.btcNodeHost);
        assertEquals(18443, local.btcNodePort);
        assertEquals(19443, local.ltcNodePort);
    }

    @Test
    public void whenSwapNodeOptionsAreSet_thenSwapNodePropertiesReflectTheirValues() {
        Config config = configWithOpts(opt(BASE_CURRENCY_NETWORK, "XMR_LOCAL"),
                opt(BTC_NODE_HOST, "192.0.2.6"), opt(BTC_NODE_PORT, 13001), opt(BTC_NODE_USERNAME, "btcuser"), opt(BTC_NODE_PASSWORD, "btcsecret"),
                opt(LTC_NODE_HOST, "192.0.2.7"), opt(LTC_NODE_PORT, 13002), opt(LTC_NODE_USERNAME, "ltcuser"), opt(LTC_NODE_PASSWORD, "ltcsecret"));
        assertEquals("192.0.2.6", config.btcNodeHost);
        assertEquals(13001, config.btcNodePort);
        assertEquals("btcuser", config.btcNodeUsername);
        assertEquals("btcsecret", config.btcNodePassword);
        assertEquals("192.0.2.7", config.ltcNodeHost);
        assertEquals(13002, config.ltcNodePort);
        assertEquals("ltcuser", config.ltcNodeUsername);
        assertEquals("ltcsecret", config.ltcNodePassword);
    }

    @Test
    public void whenBtczNetworkMixesMainnetAndTestNetworks_thenConfigExceptionIsThrown() {
        assertThrows(ConfigException.class, () -> configWithOpts(opt(BTCZ_NETWORK, "testnet")));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(BTCZ_NETWORK, "regtest")));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(BASE_CURRENCY_NETWORK, "XMR_STAGENET"), opt(BTCZ_NETWORK, "mainnet")));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(BASE_CURRENCY_NETWORK, "XMR_LOCAL"), opt(BTCZ_NETWORK, "mainnet")));
    }

    @Test
    public void whenTheBaseCurrencyNetworkIsBitcoinZ_thenItUsesItsOwnBitcoinZChain() {
        Config mainnet = configWithOpts(opt(BASE_CURRENCY_NETWORK, "BTCZ_MAINNET"));
        assertEquals("mainnet", mainnet.btczNetwork);
        assertEquals(1979, mainnet.btczNodePort);
        assertEquals(TradeCoin.BTCZ, mainnet.baseCurrencyNetwork.getCoin());
        assertFalse(mainnet.baseCurrencyNetwork.isMonero());
        assertTrue(mainnet.baseCurrencyNetwork.isMainnet());

        Config testnet = configWithOpts(opt(BASE_CURRENCY_NETWORK, "BTCZ_TESTNET"));
        assertEquals("testnet", testnet.btczNetwork);
        assertTrue(testnet.baseCurrencyNetwork.isStagenet());

        Config local = configWithOpts(opt(BASE_CURRENCY_NETWORK, "BTCZ_LOCAL"));
        assertEquals("regtest", local.btczNetwork);
        assertTrue(local.baseCurrencyNetwork.isLocal());

        assertThrows(ConfigException.class, () -> configWithOpts(opt(BASE_CURRENCY_NETWORK, "BTCZ_TESTNET"), opt(BTCZ_NETWORK, "regtest")));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(BASE_CURRENCY_NETWORK, "BTCZ_LOCAL"), opt(BTCZ_NETWORK, "testnet")));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(BASE_CURRENCY_NETWORK, "BTCZ_MAINNET"), opt(BTCZ_NETWORK, "regtest")));
    }

    @Test
    public void whenTheAppStartsWithoutANetwork_thenItRunsOnBitcoinZMainnet() throws IOException {
        Path userDataDir = Files.createTempDirectory("exchangez-config");
        Config app = new Config("ExchangeZ", userDataDir.toFile());
        assertEquals(BaseCurrencyNetwork.BTCZ_MAINNET, app.baseCurrencyNetwork);
        assertEquals("mainnet", app.btczNetwork);
        assertEquals(new File(userDataDir.toFile(), "ExchangeZ"), app.appDataDir);

        // a Monero network can still be chosen, and temporary configs keep Monero as their default
        Config monero = new Config("ExchangeZ", userDataDir.toFile(), opt(BASE_CURRENCY_NETWORK, "XMR_MAINNET").toString());
        assertTrue(monero.baseCurrencyNetwork.isMonero());
        assertTrue(configWithOpts().baseCurrencyNetwork.isMonero());
    }

    @Test
    public void whenBtczNetworkOrPortIsInvalid_thenConfigExceptionIsThrown() {
        assertThrows(ConfigException.class, () -> configWithOpts(opt(BTCZ_NETWORK, "main")));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(BTCZ_NODE_PORT, 65536)));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(BTCZ_NODE_PORT, -1)));
        assertThrows(ConfigException.class, () -> configWithOpts(opt(BTCZ_NODE_HOST, " ")));
    }

    // == TEST SUPPORT FACILITIES ========================================================

    static Config configWithOpts(Opt... opts) {
        String[] args = new String[opts.length];
        for (int i = 0; i < opts.length; i++)
            args[i] = opts[i].toString();
        return new Config(args);
    }

    static Opt opt(String name) {
        return new Opt(name);
    }

    static Opt opt(String name, Object arg) {
        return new Opt(name, arg.toString());
    }

    static class Opt {
        private final String name;
        private final String arg;

        public Opt(String name) {
            this(name, null);
        }

        public Opt(String name, String arg) {
            this.name = name;
            this.arg = arg;
        }

        @Override
        public String toString() {
            return format("--%s%s", name, arg != null ? ("=" + arg) : "");
        }
    }
}
