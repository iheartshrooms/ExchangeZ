/*
 * This file is part of Bisq.
 *
 * Bisq is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Bisq is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Bisq. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.desktop.main;

import javax.annotation.Nullable;
import java.math.BigDecimal;
import com.google.inject.Inject;

import haveno.common.ThreadUtils;
import haveno.common.Timer;
import haveno.common.UserThread;
import haveno.common.app.DevEnv;
import haveno.common.app.Version;
import haveno.common.config.Config;
import haveno.common.file.CorruptedStorageFileHandler;
import haveno.common.util.Tuple2;
import haveno.core.account.sign.SignedWitnessService;
import haveno.core.account.witness.AccountAgeWitnessService;
import haveno.core.alert.PrivateNotificationManager;
import haveno.core.api.XmrConnectionService;
import haveno.core.api.model.XmrBalanceInfo;
import haveno.core.app.HavenoSetup;
import haveno.core.btcz.BtczConnectionService;
import haveno.core.btcz.SyncEstimate;
import haveno.core.btcz.model.BtczNodeStatus;
import haveno.core.btcz.BtczOfferService;
import haveno.core.swap.SwapCoin;
import haveno.core.swap.SwapNodeService;
import haveno.core.swap.SwapNodes;
import haveno.core.app.WalletAppSetup.XmrSplashStatus;
import haveno.core.locale.CryptoCurrency;
import haveno.core.locale.CurrencyUtil;
import haveno.core.locale.Res;
import haveno.core.offer.OpenOffer;
import haveno.core.offer.OpenOfferManager;
import haveno.core.payment.AliPayAccount;
import haveno.core.payment.AmazonGiftCardAccount;
import haveno.core.payment.CryptoCurrencyAccount;
import haveno.core.payment.RevolutAccount;
import haveno.core.presentation.BalancePresentation;
import haveno.core.presentation.SupportTicketsPresentation;
import haveno.core.provider.price.MarketPrice;
import haveno.core.provider.price.PriceFeedService;
import haveno.core.trade.ArbitratorTrade;
import haveno.core.trade.HavenoUtils;
import haveno.core.trade.TradeManager;
import haveno.core.trade.Trade;
import haveno.core.user.DontShowAgainLookup;
import haveno.core.user.Preferences;
import haveno.core.user.Preferences.UseTorForXmr;
import haveno.core.user.User;
import haveno.core.util.FormattingUtils;
import haveno.core.xmr.wallet.XmrWalletService;
import haveno.desktop.Navigation;
import haveno.desktop.main.overlays.windows.TradePeriodWindow;
import haveno.desktop.main.portfolio.PortfolioView;
import haveno.desktop.main.portfolio.pendingtrades.PendingTradesView;
import haveno.desktop.app.HavenoApp;
import haveno.desktop.common.model.ViewModel;
import haveno.desktop.app.PracticeLauncher;
import haveno.desktop.components.TxIdTextField;
import haveno.desktop.main.account.AccountView;
import haveno.desktop.main.account.content.backup.BackupView;
import haveno.desktop.main.overlays.Overlay;
import haveno.desktop.main.overlays.notifications.NotificationCenter;
import haveno.desktop.main.overlays.popups.Popup;
import haveno.desktop.main.overlays.windows.DisplayAlertMessageWindow;
import haveno.desktop.main.overlays.windows.TacWindow;
import haveno.desktop.main.overlays.windows.TorNetworkSettingsWindow;
import haveno.desktop.main.overlays.windows.UpdateAmazonGiftCardAccountWindow;
import haveno.desktop.main.overlays.windows.UpdateRevolutAccountWindow;
import haveno.desktop.main.overlays.windows.WalletPasswordWindow;
import haveno.desktop.main.overlays.windows.WelcomeWindow;
import haveno.desktop.main.overlays.windows.downloadupdate.DisplayUpdateDownloadWindow;
import haveno.desktop.main.overlays.windows.downloadupdate.ReleaseCheck;
import haveno.desktop.main.overlays.windows.downloadupdate.UpdateOfferWindow;
import haveno.desktop.main.presentation.AccountPresentation;
import haveno.desktop.main.presentation.MarketPricePresentation;
import haveno.desktop.main.presentation.SettingsPresentation;
import haveno.desktop.main.shared.PriceFeedComboBoxItem;
import haveno.desktop.util.GUIUtil;
import haveno.network.p2p.BootstrapListener;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.seed.SeedNodeRepository;
import java.util.EnumMap;
import java.util.Map;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyLongProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.fxmisc.easybind.EasyBind;
import org.fxmisc.easybind.monadic.MonadicBinding;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Random;
import java.util.concurrent.TimeUnit;

@Slf4j
public class MainViewModel implements ViewModel, HavenoSetup.HavenoSetupListener {
    private final HavenoSetup havenoSetup;
    private final XmrConnectionService xmrConnectionService;
    private final BtczConnectionService btczConnectionService;
    private boolean lowDiskSpaceWarned;
    private final SyncEstimate btczSyncEstimate = new SyncEstimate(); // ExchangeZ
    private final Map<SwapCoin, SyncEstimate> swapSyncEstimates = new EnumMap<>(SwapCoin.class);
    private final SwapNodes swapNodes;
    private final User user;
    private final BalancePresentation balancePresentation;
    private final SupportTicketsPresentation supportTicketsPresentation;
    private final MarketPricePresentation marketPricePresentation;
    private final AccountPresentation accountPresentation;
    private final SettingsPresentation settingsPresentation;
    private final P2PService p2PService;
    private final TradeManager tradeManager;
    private final OpenOfferManager openOfferManager;
    @Getter
    private final Preferences preferences;
    private final PrivateNotificationManager privateNotificationManager;
    private final WalletPasswordWindow walletPasswordWindow;
    private final NotificationCenter notificationCenter;
    private final TacWindow tacWindow;
    @Getter
    private final PriceFeedService priceFeedService;
    private final Config config;
    private final ReleaseCheck releaseCheck; // ExchangeZ: looks for newer ExchangeZ releases on GitHub
    private final SeedNodeRepository seedNodeRepository;
    private final AccountAgeWitnessService accountAgeWitnessService;
    @Getter
    private final TorNetworkSettingsWindow torNetworkSettingsWindow;
    private final CorruptedStorageFileHandler corruptedStorageFileHandler;
    private final Navigation navigation;

    @Getter
    private final BooleanProperty showAppScreen = new SimpleBooleanProperty();
    @Getter
    private final ReadOnlyBooleanProperty passwordRecoveryRequired;
    private final BooleanProperty isSplashScreenRemoved = new SimpleBooleanProperty();
    private final StringProperty footerVersionInfo = new SimpleStringProperty();
    private Timer checkNumberOfXmrPeersTimer;
    private Timer checkNumberOfP2pNetworkPeersTimer;
    @SuppressWarnings("FieldCanBeLocal")
    private MonadicBinding<Boolean> tradesAndUIReady;
    private final Queue<Overlay<?>> popupQueue = new PriorityQueue<>(Comparator.comparing(Overlay::getDisplayOrderPriority));
    private Popup moneroConnectionErrorPopup;


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Constructor
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Inject
    public MainViewModel(HavenoSetup havenoSetup,
                         XmrConnectionService xmrConnectionService,
                         XmrWalletService xmrWalletService,
                         BtczConnectionService btczConnectionService,
                         SwapNodes swapNodes,
                         User user,
                         BalancePresentation balancePresentation,
                         SupportTicketsPresentation supportTicketsPresentation,
                         MarketPricePresentation marketPricePresentation,
                         AccountPresentation accountPresentation,
                         SettingsPresentation settingsPresentation,
                         P2PService p2PService,
                         TradeManager tradeManager,
                         OpenOfferManager openOfferManager,
                         Preferences preferences,
                         PrivateNotificationManager privateNotificationManager,
                         WalletPasswordWindow walletPasswordWindow,
                         NotificationCenter notificationCenter,
                         TacWindow tacWindow,
                         PriceFeedService priceFeedService,
                         Config config,
                         AccountAgeWitnessService accountAgeWitnessService,
                         TorNetworkSettingsWindow torNetworkSettingsWindow,
                         CorruptedStorageFileHandler corruptedStorageFileHandler,
                         Navigation navigation,
                         ReleaseCheck releaseCheck,
                         SeedNodeRepository seedNodeRepository) {
        this.havenoSetup = havenoSetup;
        this.seedNodeRepository = seedNodeRepository;
        this.releaseCheck = releaseCheck;
        this.xmrConnectionService = xmrConnectionService;
        this.btczConnectionService = btczConnectionService;
        this.swapNodes = swapNodes;
        passwordRecoveryRequired = xmrWalletService.passwordRecoveryRequiredProperty();
        this.user = user;
        this.balancePresentation = balancePresentation;
        this.supportTicketsPresentation = supportTicketsPresentation;
        this.marketPricePresentation = marketPricePresentation;
        this.accountPresentation = accountPresentation;
        this.settingsPresentation = settingsPresentation;
        this.p2PService = p2PService;
        this.tradeManager = tradeManager;
        this.openOfferManager = openOfferManager;
        this.preferences = preferences;
        this.privateNotificationManager = privateNotificationManager;
        this.walletPasswordWindow = walletPasswordWindow;
        this.notificationCenter = notificationCenter;
        this.tacWindow = tacWindow;
        this.priceFeedService = priceFeedService;
        this.config = config;
        this.accountAgeWitnessService = accountAgeWitnessService;
        this.torNetworkSettingsWindow = torNetworkSettingsWindow;
        this.corruptedStorageFileHandler = corruptedStorageFileHandler;
        this.navigation = navigation;

        TxIdTextField.setPreferences(preferences);

        TxIdTextField.setXmrWalletService(xmrWalletService);

        GUIUtil.setPreferences(preferences);

        setupHandlers();
        havenoSetup.addHavenoSetupListener(this);

        // persisted trades are loaded and not yet initialized, so later trade activity notifies
        notificationCenter.onTradesRestored();
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // HavenoSetupListener
    ///////////////////////////////////////////////////////////////////////////////////////////

    @Override
    public void onSetupComplete() {
        releaseCheck.start(this::offerUpdate);
        setupLowDiskSpaceWarning();

        // We handle the trade period here as we display a global popup if we reached dispute time
        tradesAndUIReady = EasyBind.combine(isSplashScreenRemoved, tradeManager.tradesInitializedProperty(),
                (a, b) -> a && b);
        tradesAndUIReady.subscribe((observable, oldValue, newValue) -> {
            if (newValue) {
                ThreadUtils.submitToPool(() -> {
                    tradeManager.getOpenTrades().forEach(trade -> {

                        // check initialization error
                        if (trade.getInitError() != null) {
                            new Popup().warning("Error initializing trade" + " " + trade.getShortId() + "\n\n" +
                                    trade.getInitError().getMessage())
                                    .show();
                            return;
                        }

                        // check trade period
                        String key;
                        switch (trade.getPeriodState()) {
                            case FIRST_HALF:
                                break;
                            case SECOND_HALF:
                            case TRADE_PERIOD_OVER:
                                key = (trade.getPeriodState() == Trade.TradePeriodState.SECOND_HALF ?
                                        "displayHalfTradePeriodOver" : "displayTradePeriodOver") + trade.getId();
                                if (DontShowAgainLookup.showAgain(key)) {
                                    DontShowAgainLookup.dontShowAgain(key, true);
                                    if (trade instanceof ArbitratorTrade) break; // skip popup if arbitrator trade
                                    UserThread.execute(() -> {
                                        if (trade.isPayoutPublished()) return;
                                        new TradePeriodWindow(trade).onAction(() -> navigation.navigateToWithData(trade,
                                                MainView.class, PortfolioView.class, PendingTradesView.class)).show();
                                    });
                                }
                                break;
                        }
                    });
                });
            }
        });

        setupP2PNumPeersWatcher();

        marketPricePresentation.setup();
        accountPresentation.setup();
        settingsPresentation.setup();

        if (DevEnv.isDevMode()) {
            preferences.setShowOwnOffersInOfferBook(true);
            setupDevDummyPaymentAccounts();
        }

        UserThread.execute(() -> getShowAppScreen().set(true));
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // UI handlers
    ///////////////////////////////////////////////////////////////////////////////////////////

    // After showAppScreen is set and splash screen is faded out
    void onSplashScreenRemoved() {
        isSplashScreenRemoved.set(true);

        // Delay that as we want to know what is the current path of the navigation which is set
        // in MainView showAppScreen handler
        notificationCenter.onAllServicesAndViewsInitialized();

        maybeShowPopupsFromQueue();
    }

    void maybeShowWelcomeWindow() {
        if (Config.baseCurrencyNetwork().isStagenet() || Config.baseCurrencyNetwork().isMainnet()) {
            String key = Config.baseCurrencyNetwork().isStagenet() ? "welcome.stagenet" : "welcome.mainnet";
            if (DontShowAgainLookup.showAgain(key)) {
                new WelcomeWindow()
                        .dontShowAgainId(key)
                        .show();
            }
        }
    }

    void onOpenDownloadWindow() {
        havenoSetup.displayAlertIfPresent(user.getDisplayedAlert(), true);
    }

    void setPriceFeedComboBoxItem(PriceFeedComboBoxItem item) {
        marketPricePresentation.setPriceFeedComboBoxItem(item);
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // Private
    ///////////////////////////////////////////////////////////////////////////////////////////

    // ExchangeZ: a newer release is out; its notes, then Download (signed installer, checked) or Later (asked again tomorrow)
    private void offerUpdate(ReleaseCheck.Release release) {
        UpdateOfferWindow.show(release, config, releaseCheck);
    }

    /**
     * Whether this is the live network but no seed nodes are known yet, so no offers or traders can be found.
     */
    private boolean isLiveNetworkNotRunning() {
        return config.baseCurrencyNetwork.isMainnet() && seedNodeRepository.getSeedNodeAddresses().isEmpty();
    }

    private void showLiveNetworkNotRunning() {
        PracticeLauncher practiceLauncher = new PracticeLauncher(config);
        Popup popup = new Popup().headLine(Res.get("popup.liveNetworkNotRunning.headline"))
                .information(Res.get("popup.liveNetworkNotRunning.msg"));
        if (practiceLauncher.isSupported()) {
            popup.actionButtonText(Res.get("setting.preferences.openPractice"))
                    .onAction(() -> {
                        boolean opened = practiceLauncher.open();
                        new Popup().information(Res.get(opened ? "setting.preferences.openPractice.opening" : "setting.preferences.openPractice.failed")).show();
                    })
                    .closeButtonText(Res.get("shared.close"));
        }
        popup.show();
    }

    private void setupHandlers() {
        havenoSetup.setDisplayTacHandler(acceptedHandler -> UserThread.runAfter(() -> {
            //noinspection FunctionalExpressionCanBeFolded
            tacWindow.onAction(acceptedHandler::run).show();
        }, 1));

        havenoSetup.setDisplayMoneroConnectionFallbackHandler(connectionError -> {
            if (connectionError == null) {
                if (moneroConnectionErrorPopup != null) moneroConnectionErrorPopup.hide();
            } else {
                switch (connectionError) {
                    case LOCAL:
                        moneroConnectionErrorPopup = new Popup()
                                .headLine(Res.get("xmrConnectionError.headline"))
                                .warning(Res.get("xmrConnectionError.localNode"))
                                .actionButtonText(Res.get("xmrConnectionError.localNode.start"))
                                .onAction(() -> {
                                    log.warn("User has chosen to start local node.");
                                    new Thread(() -> {
                                        try {
                                            HavenoUtils.xmrConnectionService.startLocalNode();
                                        } catch (Exception e) {
                                            log.error("Error starting local node: {}", e.getMessage(), e);
                                            new Popup()
                                                    .headLine(Res.get("xmrConnectionError.localNode.start.error"))
                                                    .warning(e.getMessage())
                                                    .closeButtonText(Res.get("shared.close"))
                                                    .onClose(() -> havenoSetup.getConnectionServiceFallbackType().set(null))
                                                    .show();
                                        } finally {
                                            havenoSetup.getConnectionServiceFallbackType().set(null);
                                        }
                                    }).start();
                                })
                                .secondaryActionButtonText(Res.get("xmrConnectionError.localNode.fallback"))
                                .onSecondaryAction(() -> {
                                    log.warn("User has chosen to fallback to the next best available Monero node.");
                                    new Thread(() -> {
                                        HavenoUtils.xmrConnectionService.fallbackToBestConnection();
                                        havenoSetup.getConnectionServiceFallbackType().set(null);
                                    }).start();
                                })
                                .closeButtonText(Res.get("shared.shutDown"))
                                .onClose(HavenoApp.getShutDownHandler());
                        break;
                    case CUSTOM:
                        moneroConnectionErrorPopup = new Popup()
                                .headLine(Res.get("xmrConnectionError.headline"))
                                .warning(Res.get("xmrConnectionError.customNodes"))
                                .actionButtonText(Res.get("shared.yes"))
                                .onAction(() -> {
                                    new Thread(() -> {
                                        HavenoUtils.xmrConnectionService.fallbackToBestConnection();
                                        havenoSetup.getConnectionServiceFallbackType().set(null);
                                    }).start();
                                })
                                .closeButtonText(Res.get("shared.no"))
                                .onClose(() -> {
                                    log.warn("User has declined to fallback to the next best available Monero node.");
                                    havenoSetup.getConnectionServiceFallbackType().set(null);
                                });
                        break;
                    case PROVIDED:
                        moneroConnectionErrorPopup = new Popup()
                                .headLine(Res.get("xmrConnectionError.headline"))
                                .warning(Res.get("xmrConnectionError.providedNodes"))
                                .actionButtonText(Res.get("shared.yes"))
                                .onAction(() -> {
                                    new Thread(() -> {
                                        HavenoUtils.xmrConnectionService.fallbackToBestConnection();
                                        havenoSetup.getConnectionServiceFallbackType().set(null);
                                    }).start();
                                })
                                .closeButtonText(Res.get("shared.no"))
                                .onClose(() -> {
                                    log.warn("User has declined to fallback to the next best available Monero node.");
                                    havenoSetup.getConnectionServiceFallbackType().set(null);
                                });
                        break;
                }
                moneroConnectionErrorPopup.show();
            }
        });
        
        havenoSetup.setDisplayTorNetworkSettingsHandler(show -> UserThread.execute(() -> {
            if (show) {
                torNetworkSettingsWindow.show();
            } else if (torNetworkSettingsWindow.isDisplayed()) {
                torNetworkSettingsWindow.hide();
            }
        }));

        havenoSetup.setChainFileLockedExceptionHandler(msg -> new Popup().warning(msg)
                .useShutDownButton()
                .show());
        tradeManager.setLockedUpFundsHandler(msg -> new Popup().width(850).warning(msg).show());

        openOfferManager.setReserveFailureHandler(offer -> UserThread.execute(() ->
                new Popup().warning(Res.get("createOffer.reserveFailure", offer.getShortId())).show()));

        havenoSetup.setDisplayUpdateHandler((alert, key) -> new DisplayUpdateDownloadWindow(alert, config, releaseCheck.createHttpClient())
                .actionButtonText(Res.get("displayUpdateDownloadWindow.button.downloadLater"))
                .onAction(() -> {
                    preferences.dontShowAgain(key, false); // update later
                })
                .closeButtonText(Res.get("shared.cancel"))
                .onClose(() -> {
                    preferences.dontShowAgain(key, true); // ignore update
                })
                .show());
        havenoSetup.setDisplayAlertHandler(alert -> new DisplayAlertMessageWindow()
                .alertMessage(alert)
                .closeButtonText(Res.get("shared.close"))
                .onClose(() -> user.setDisplayedAlert(alert))
                .show());
        havenoSetup.setDisplayPrivateNotificationHandler(privateNotification ->
                new Popup().headLine(Res.get("popup.privateNotification.headline"))
                        .attention(privateNotification.getMessage())
                        .onClose(privateNotificationManager::removePrivateNotification)
                        .useIUnderstandButton()
                        .show());
        havenoSetup.setDisplaySecurityRecommendationHandler(key ->
                new Popup().headLine(Res.get("popup.securityRecommendation.headline"))
                        .information(Res.get(BtczOfferService.isBitcoinZ() ? "popup.securityRecommendation.msg.btcz" : "popup.securityRecommendation.msg"))
                        .dontShowAgainId(key)
                        .show());
        havenoSetup.setDisplaySignedByArbitratorHandler(key -> accountPresentation.showOneTimeAccountSigningPopup(
                key, "popup.accountSigning.signedByArbitrator"));
        havenoSetup.setDisplaySignedByPeerHandler(key -> accountPresentation.showOneTimeAccountSigningPopup(
                key, "popup.accountSigning.signedByPeer", String.valueOf(SignedWitnessService.SIGNER_AGE_DAYS)));
        havenoSetup.setDisplayPeerLimitLiftedHandler(key -> accountPresentation.showOneTimeAccountSigningPopup(
                key, "popup.accountSigning.peerLimitLifted"));
        havenoSetup.setDisplayPeerSignerHandler(key -> accountPresentation.showOneTimeAccountSigningPopup(
                key, "popup.accountSigning.peerSigner"));

        havenoSetup.setWrongOSArchitectureHandler(msg -> new Popup().warning(msg).show());

        havenoSetup.setRejectedTxErrorMessageHandler(msg -> new Popup().width(850).warning(msg).show());

        havenoSetup.setShowPopupIfInvalidXmrConfigHandler(this::showPopupIfInvalidXmrConfig);

        havenoSetup.setRevolutAccountsUpdateHandler(revolutAccountList -> {
            // We copy the array as we will mutate it later
            showRevolutAccountUpdateWindow(new ArrayList<>(revolutAccountList));
        });
        havenoSetup.setAmazonGiftCardAccountsUpdateHandler(amazonGiftCardAccountList -> {
            // We copy the array as we will mutate it later
            showAmazonGiftCardAccountUpdateWindow(new ArrayList<>(amazonGiftCardAccountList));
        });
        havenoSetup.setOsxKeyLoggerWarningHandler(() -> { });
        havenoSetup.setQubesOSInfoHandler(() -> {
            String key = "qubesOSSetupInfo";
            if (preferences.showAgain(key)) {
                new Popup().information(Res.get("popup.info.qubesOSSetupInfo"))
                        .closeButtonText(Res.get("shared.iUnderstand"))
                        .dontShowAgainId(key)
                        .show();
            }
        });

        havenoSetup.setDownGradePreventionHandler(lastVersion -> {
            new Popup().warning(Res.get("popup.warn.downGradePrevention", lastVersion, Version.VERSION))
                    .useShutDownButton()
                    .hideCloseButton()
                    .show();
        });

        havenoSetup.setTorAddressUpgradeHandler(() -> new Popup().information(Res.get("popup.info.torMigration.msg"))
                .actionButtonTextWithGoTo("account.menu.backup")
                .onAction(() -> {
                    navigation.setReturnPath(navigation.getCurrentPath());
                    navigation.navigateTo(MainView.class, AccountView.class, BackupView.class);
                }).show());

        corruptedStorageFileHandler.getFiles().ifPresent(files -> new Popup()
                .warning(Res.get("popup.warning.incompatibleDB", files.toString(), config.appDataDir))
                .useShutDownButton()
                .show());

        havenoSetup.setFilterWarningHandler(warning -> {
            // ExchangeZ: with no seed nodes there is no network to send a filter, so say what that really means
            if (isLiveNetworkNotRunning()) showLiveNetworkNotRunning();
            else new Popup().warning(warning).show();
        });

        this.footerVersionInfo.setValue(FormattingUtils.formatVersion());
        this.getNewVersionAvailableProperty().addListener((observable, oldValue, newValue) -> {
            if (newValue) {
                this.footerVersionInfo.setValue(FormattingUtils.formatVersion() + " " + Res.get("mainView.version.update"));
            } else {
                this.footerVersionInfo.setValue(FormattingUtils.formatVersion());
            }
        });

        if (p2PService.isBootstrapped()) {
            setupInvalidOpenOffersHandler();
        } else {
            p2PService.addP2PServiceListener(new BootstrapListener() {
                @Override
                public void onDataReceived() {
                    setupInvalidOpenOffersHandler();
                }
            });
        }
    }

    private void showRevolutAccountUpdateWindow(List<RevolutAccount> revolutAccountList) {
        if (!revolutAccountList.isEmpty()) {
            RevolutAccount revolutAccount = revolutAccountList.get(0);
            revolutAccountList.remove(0);
            new UpdateRevolutAccountWindow(revolutAccount, user).onClose(() -> {
                // We delay a bit in case we have multiple account for better UX
                UserThread.runAfter(() -> showRevolutAccountUpdateWindow(revolutAccountList), 300, TimeUnit.MILLISECONDS);
            }).show();
        }
    }

    private void showAmazonGiftCardAccountUpdateWindow(List<AmazonGiftCardAccount> amazonGiftCardAccountList) {
        if (!amazonGiftCardAccountList.isEmpty()) {
            AmazonGiftCardAccount amazonGiftCardAccount = amazonGiftCardAccountList.get(0);
            amazonGiftCardAccountList.remove(0);
            new UpdateAmazonGiftCardAccountWindow(amazonGiftCardAccount, user).onClose(() -> {
                // We delay a bit in case we have multiple account for better UX
                UserThread.runAfter(() -> showAmazonGiftCardAccountUpdateWindow(amazonGiftCardAccountList), 300, TimeUnit.MILLISECONDS);
            }).show();
        }
    }

    private void setupP2PNumPeersWatcher() {
        p2PService.getNumConnectedPeers().addListener((observable, oldValue, newValue) -> {
            int numPeers = (int) newValue;
            if ((int) oldValue > 0 && numPeers == 0) {
                // give a bit of tolerance
                if (checkNumberOfP2pNetworkPeersTimer != null)
                    checkNumberOfP2pNetworkPeersTimer.stop();

                checkNumberOfP2pNetworkPeersTimer = UserThread.runAfter(() -> {
                    // check again numPeers
                    if (p2PService.getNumConnectedPeers().get() == 0) {
                        getP2pNetworkWarnMsg().set(Res.get("mainView.networkWarning.allConnectionsLost", Res.get("shared.P2P")));
                        getP2pNetworkLabelId().set("splash-error-state-msg");
                    } else {
                        getP2pNetworkWarnMsg().set(null);
                        getP2pNetworkLabelId().set("footer-pane");
                    }
                }, 5);
            } else if ((int) oldValue == 0 && numPeers > 0) {
                if (checkNumberOfP2pNetworkPeersTimer != null)
                    checkNumberOfP2pNetworkPeersTimer.stop();

                getP2pNetworkWarnMsg().set(null);
                getP2pNetworkLabelId().set("footer-pane");
            }
        });

        // clear stale startup warning if peers connected before this watcher was registered
        if (p2PService.getNumConnectedPeers().get() > 0) {
            getP2pNetworkWarnMsg().set(null);
            getP2pNetworkLabelId().set("footer-pane");
        }
    }

    private void showPopupIfInvalidXmrConfig() {
        preferences.setMoneroNodesOptionOrdinal(0);
        new Popup().warning(Res.get("settings.net.warn.invalidXmrConfig"))
                .hideCloseButton()
                .useShutDownButton()
                .show();
    }

    private void setupDevDummyPaymentAccounts() {
        if (user.getPaymentAccounts() != null && user.getPaymentAccounts().isEmpty()) {
            AliPayAccount aliPayAccount = new AliPayAccount();
            aliPayAccount.init();
            aliPayAccount.setAccountNr("dummy_" + new Random().nextInt(100));
            aliPayAccount.setAccountName("AliPayAccount dummy");// Don't translate only for dev
            user.addPaymentAccount(aliPayAccount);

            if (p2PService.isBootstrapped()) {
                accountAgeWitnessService.publishMyAccountAgeWitness(aliPayAccount.getPaymentAccountPayload());
            } else {
                p2PService.addP2PServiceListener(new BootstrapListener() {
                    @Override
                    public void onDataReceived() {
                        accountAgeWitnessService.publishMyAccountAgeWitness(aliPayAccount.getPaymentAccountPayload());
                    }
                });
            }

            CryptoCurrencyAccount cryptoCurrencyAccount = new CryptoCurrencyAccount();
            cryptoCurrencyAccount.init();
            cryptoCurrencyAccount.setAccountName("ETH dummy");// Don't translate only for dev
            cryptoCurrencyAccount.setAddress("0x" + new Random().nextInt(1000000));
            Optional<CryptoCurrency> eth = CurrencyUtil.getCryptoCurrency("ETH");
            eth.ifPresent(cryptoCurrencyAccount::setSingleTradeCurrency);

            user.addPaymentAccount(cryptoCurrencyAccount);
        }
    }

    private void setupInvalidOpenOffersHandler() {
        openOfferManager.getInvalidOffers().addListener((ListChangeListener<Tuple2<OpenOffer, String>>) c -> {
            c.next();
            if (c.wasAdded()) {
                handleInvalidOpenOffers(c.getAddedSubList());
            }
        });
        handleInvalidOpenOffers(openOfferManager.getInvalidOffers());
    }

    private void handleInvalidOpenOffers(List<? extends Tuple2<OpenOffer, String>> list) {
        list.forEach(tuple2 -> {
            String errorMsg = tuple2.second;
            OpenOffer openOffer = tuple2.first;
            new Popup().warning(errorMsg)
                    .width(1000)
                    .actionButtonText(Res.get("shared.removeOffer"))
                    .onAction(() -> {
                        openOfferManager.removeOpenOffer(openOffer, () -> {
                            log.info("Invalid open offer with ID {} was successfully removed.", openOffer.getId());
                        }, log::error);

                    })
                    .hideCloseButton()
                    .show();
        });
    }


    ///////////////////////////////////////////////////////////////////////////////////////////
    // MainView delegate getters
    ///////////////////////////////////////////////////////////////////////////////////////////

    BooleanProperty getNewVersionAvailableProperty() {
        return havenoSetup.getNewVersionAvailableProperty();
    }

    BooleanProperty getShowOpenSupportTicketsNotification() {
        return supportTicketsPresentation.getShowOpenSupportTicketsNotification();
    }

    ReadOnlyBooleanProperty getUnreadPortfolio() {
        return notificationCenter.unreadPortfolioProperty();
    }

    ReadOnlyLongProperty getOpenTradeCount() {
        return notificationCenter.openTradeCountProperty();
    }

    ReadOnlyLongProperty getUnreadTradeCount() {
        return notificationCenter.unreadTradeCountProperty();
    }

    IntegerProperty getNumOpenSupportTickets() {
        return supportTicketsPresentation.getNumOpenSupportTickets();
    }

    StringProperty getAvailableBalance() {
        return balancePresentation.getAvailableBalance();
    }

    ReadOnlyObjectProperty<XmrBalanceInfo> balanceInfoProperty() {
        return balancePresentation.balanceInfoProperty();
    }

    ReadOnlyObjectProperty<MarketPrice> balancePriceProperty() {
        return marketPricePresentation.balancePriceProperty();
    }

    StringProperty getReservedBalance() {
        return balancePresentation.getReservedBalance();
    }

    StringProperty getPendingBalance() {
        return balancePresentation.getPendingBalance();
    }

    boolean hasOpenOffers() {
        return !openOfferManager.getObservableList().isEmpty();
    }


    // Wallet
    StringProperty getXmrInfo() {
        final StringProperty combinedInfo = new SimpleStringProperty();
        combinedInfo.bind(havenoSetup.getXmrInfo());
        return combinedInfo;
    }

    ReadOnlyObjectProperty<BtczNodeStatus> getBtczNodeStatus() {
        return btczConnectionService.statusProperty();
    }

    public static String formatBtczInfo(BtczNodeStatus status) {
        switch (status.getState()) {
            case NOT_CONFIGURED:
                return Res.get("mainView.footer.btczInfo.notConfigured");
            case CONNECTING:
                return Res.get("mainView.footer.btczInfo.connecting");
            case STARTING:
                // the node ExchangeZ runs says what it is doing, e.g. how much of its first download is done
                return status.getMessage() == null ? Res.get("mainView.footer.btczInfo.starting") : Res.get("mainView.footer.btczInfo.preparing", status.getMessage());
            case SYNCING:
                // the node ExchangeZ runs may be reading the chain copy of its first start, which raises its header count
                if (status.getMessage() != null) return Res.get("mainView.footer.btczInfo.importing", status.getChainInfo().getHeaders());
                return Res.get("mainView.footer.btczInfo.syncing", status.getChainInfo().getBlocks(), status.getChainInfo().getHeaders());
            case SYNCED:
                return Res.get("mainView.footer.btczInfo.synced", status.getChainInfo().getBlocks());
            case WRONG_NETWORK:
                return Res.get("mainView.footer.btczInfo.wrongNetwork");
            case OFFLINE:
                return Res.get("mainView.footer.btczInfo.offline");
            default:
                return Res.get("mainView.footer.btczInfo.error");
        }
    }

    /**
     * ExchangeZ: the BitcoinZ status for the footer, which also says when the disk of the node the
     * app runs is nearly full.
     */
    String formatBtczFooter(BtczNodeStatus status) {
        String info = withSyncEstimate(formatBtczInfo(status), status, btczSyncEstimate);
        if (!btczConnectionService.isLowOnDiskSpace()) return info;
        return info + " · " + Res.get("mainView.footer.btczInfo.lowDisk");
    }

    // ExchangeZ: warns once when the disk of the node the app runs gets nearly full, and again if it fills up again after space was freed
    private void setupLowDiskSpaceWarning() {
        btczConnectionService.statusProperty().addListener((observable, oldValue, status) -> {
            long free = btczConnectionService.getFreeDiskSpace();
            if (btczConnectionService.isLowOnDiskSpace() && !lowDiskSpaceWarned) {
                lowDiskSpaceWarned = true;
                new Popup().warning(Res.get("popup.btczNode.lowDisk", formatGigabytes(free),
                        btczConnectionService.getManagedNodeDataDir().getAbsolutePath())).show();
            } else if (free > BtczConnectionService.LOW_DISK_SPACE_BYTES * 3 / 2) {
                lowDiskSpaceWarned = false;
            }
        });
    }

    private static String formatGigabytes(long bytes) {
        return String.format(Locale.US, "%.1f", bytes / 1_000_000_000.0);
    }

    /**
     * Details for the BitcoinZ status tooltip: which node and network, plus the problem if there is one.
     */
    String getBtczInfoTooltip(BtczNodeStatus status) {
        if (status.getState() == BtczNodeStatus.State.NOT_CONFIGURED) return Res.get("mainView.footer.btczInfo.tooltip.notConfigured");
        String node = btczConnectionService.getManagedNodeDataDir() != null
                ? Res.get("mainView.footer.btczInfo.tooltip.managed", config.btczNetwork, btczConnectionService.getManagedNodeDataDir().getAbsolutePath()) : Res.get("mainView.footer.btczInfo.tooltip", config.btczNodeHost, String.valueOf(config.btczNodePort), config.btczNetwork);
        if (btczConnectionService.isLowOnDiskSpace()) node += "\n" + Res.get("mainView.footer.btczInfo.tooltip.lowDisk", formatGigabytes(btczConnectionService.getFreeDiskSpace()));
        return status.getMessage() == null ? node : node + "\n" + status.getMessage();
    }

    // ExchangeZ: a swap coin's US dollar price, for the header
    @Nullable
    BigDecimal getUsdPerCoin(String coinCode) {
        return priceFeedService.getUsdPerCoin(coinCode);
    }

    List<SwapNodeService> getConfiguredSwapNodes() {
        return BtczOfferService.isBitcoinZ() ? swapNodes.getConfigured() : List.of();
    }

    /**
     * ExchangeZ: a swap node's status for the footer, with how far its sync is and the time left.
     */
    String formatSwapFooter(SwapCoin coin, BtczNodeStatus status) {
        return withSyncEstimate(formatSwapNodeInfo(coin, status), status, swapSyncEstimates.computeIfAbsent(coin, c -> new SyncEstimate()));
    }

    // ExchangeZ: "…: syncing, block x of y" becomes "…: syncing 42%, block x of y, about 3 hours left"
    private static String withSyncEstimate(String info, BtczNodeStatus status, SyncEstimate estimate) {
        if (status.getState() != BtczNodeStatus.State.SYNCING || status.getMessage() != null || status.getChainInfo() == null) return info;
        double progress = SyncEstimate.progressOf(status.getChainInfo());
        estimate.add(System.currentTimeMillis(), progress);
        String percent = String.format(Locale.US, "%.0f%%", Math.floor(progress * 100));
        String withPercent = info.replaceFirst(": " + Pattern.quote(Res.get("mainView.footer.syncingWord")) + ",",
                Matcher.quoteReplacement(": " + Res.get("mainView.footer.syncingWord") + " " + percent + ","));
        OptionalLong left = estimate.remainingMs();
        return left.isPresent() ? withPercent + ", " + formatTimeLeft(left.getAsLong()) : withPercent;
    }

    static String formatTimeLeft(long ms) {
        long minutes = Math.max(1, Math.round(ms / 60_000.0));
        if (minutes < 60) return Res.get("mainView.footer.timeLeft.minutes", Math.max(5, Math.round(minutes / 5.0) * 5));
        long hours = Math.round(minutes / 60.0);
        if (hours < 48) return Res.get(hours == 1 ? "mainView.footer.timeLeft.hour" : "mainView.footer.timeLeft.hours", hours);
        return Res.get("mainView.footer.timeLeft.days", Math.round(hours / 24.0));
    }

    public static String formatSwapNodeInfo(SwapCoin coin, BtczNodeStatus status) {
        String name = coin.getDisplayName();
        switch (status.getState()) {
            case CONNECTING:
                return Res.get("mainView.footer.swapNodeInfo.connecting", name);
            case STARTING:
                // a node ExchangeZ runs says what it is doing, such as downloading its program
                return status.getMessage() != null ? name + ": " + status.getMessage() : Res.get("mainView.footer.swapNodeInfo.starting", name);
            case SYNCING:
                // with what a Bitcoin node the app runs is doing meanwhile, such as downloading a snapshot
                String syncing = Res.get("mainView.footer.swapNodeInfo.syncing", name, status.getChainInfo().getBlocks(), status.getChainInfo().getHeaders());
                return status.getMessage() != null ? syncing + " · " + status.getMessage() : syncing;
            case SYNCED:
                return Res.get("mainView.footer.swapNodeInfo.synced", name, status.getChainInfo().getBlocks());
            case WRONG_NETWORK:
                return Res.get("mainView.footer.swapNodeInfo.wrongNetwork", name);
            case OFFLINE:
                return Res.get("mainView.footer.swapNodeInfo.offline", name);
            default:
                return Res.get("mainView.footer.swapNodeInfo.error", name);
        }
    }

    /**
     * Details for a swap coin's status tooltip: which node and network, plus the problem if there is one.
     */
    String getSwapNodeInfoTooltip(SwapCoin coin, BtczNodeStatus status) {
        String host = coin == SwapCoin.BTC ? config.btcNodeHost : config.ltcNodeHost;
        int port = coin == SwapCoin.BTC ? config.btcNodePort : config.ltcNodePort;
        String node = Res.get("mainView.footer.swapNodeInfo.tooltip", coin.getDisplayName(), host, String.valueOf(port),
                coin.getExpectedChain(config.btczNetwork));
        return status.getMessage() == null ? node : node + "\n" + status.getMessage();
    }

    StringProperty getCombinedFooterInfo() {
        final StringProperty combinedInfo = new SimpleStringProperty();
        combinedInfo.bind(Bindings.concat(this.footerVersionInfo, " "));
        return combinedInfo;
    }

    StringProperty getConnectionServiceErrorMsg() {
        return havenoSetup.getConnectionServiceErrorMsg();
    }

    StringProperty getTopErrorMsg() {
        return havenoSetup.getTopErrorMsg();
    }

    ObjectProperty<XmrSplashStatus> getXmrSplashStatus() {
        return havenoSetup.getXmrSplashStatus();
    }

    ObjectProperty<UseTorForXmr> getUseTorForXmr() {
        return havenoSetup.getUseTorForXmr();
    }

    // P2P
    StringProperty getP2PNetworkInfo() {
        return havenoSetup.getP2PNetworkInfo();
    }

    BooleanProperty getSplashP2PNetworkAnimationVisible() {
        return havenoSetup.getSplashP2PNetworkAnimationVisible();
    }

    StringProperty getP2pNetworkWarnMsg() {
        return havenoSetup.getP2pNetworkWarnMsg();
    }

    StringProperty getP2PNetworkIconId() {
        return havenoSetup.getP2PNetworkIconId();
    }

    StringProperty getP2PNetworkStatusIconId() {
        return havenoSetup.getP2PNetworkStatusIconId();
    }

    BooleanProperty getUpdatedDataReceived() {
        return havenoSetup.getUpdatedDataReceived();
    }

    StringProperty getP2pNetworkLabelId() {
        return havenoSetup.getP2pNetworkLabelId();
    }

    // marketPricePresentation
    ObjectProperty<PriceFeedComboBoxItem> getSelectedPriceFeedComboBoxItemProperty() {
        return marketPricePresentation.getSelectedPriceFeedComboBoxItemProperty();
    }

    BooleanProperty getIsFiatCurrencyPriceFeedSelected() {
        return marketPricePresentation.getIsFiatCurrencyPriceFeedSelected();
    }

    BooleanProperty getIsExternallyProvidedPrice() {
        return marketPricePresentation.getIsExternallyProvidedPrice();
    }

    BooleanProperty getIsPriceAvailable() {
        return marketPricePresentation.getIsPriceAvailable();
    }

    IntegerProperty getMarketPriceUpdated() {
        return marketPricePresentation.getMarketPriceUpdated();
    }

    StringProperty getMarketPrice() {
        return marketPricePresentation.getMarketPrice();
    }

    public ObservableList<PriceFeedComboBoxItem> getPriceFeedComboBoxItems() {
        return marketPricePresentation.getAvailablePriceFeedComboBoxItems();
    }

    // We keep accountPresentation support even it is not used atm. But if we add a new feature and
    // add a badge again it will be needed.
    @SuppressWarnings("unused")
    public BooleanProperty getShowAccountUpdatesNotification() {
        return accountPresentation.getShowAccountUpdatesNotification();
    }

    public BooleanProperty getShowSettingsUpdatesNotification() {
        return settingsPresentation.getShowSettingsUpdatesNotification();
    }

    private void maybeShowPopupsFromQueue() {
        if (!popupQueue.isEmpty()) {
            Overlay<?> overlay = popupQueue.poll();
            overlay.getIsHiddenProperty().addListener((observable, oldValue, newValue) -> {
                if (newValue) {
                    UserThread.runAfter(this::maybeShowPopupsFromQueue, 2);
                }
            });
            overlay.show();
        }
    }

    public String getP2pConnectionSummary() {
        return Res.get("mainView.status.connections",
                p2PService.getNetworkNode().getInboundConnectionCount(),
                p2PService.getNetworkNode().getOutboundConnectionCount());
    }
}
