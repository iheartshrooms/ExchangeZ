package haveno.core.filter;

import haveno.common.config.Config;
import haveno.common.crypto.Sig;
import haveno.core.provider.ProvidersRepository;
import haveno.core.user.Preferences;
import haveno.core.user.User;
import haveno.network.p2p.P2PService;
import haveno.network.p2p.network.BanFilter;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import org.bitcoinj.core.ECKey;
import org.bitcoinj.core.Sha256Hash;
import org.bouncycastle.util.encoders.Base64;
import org.junit.jupiter.api.Test;

import static haveno.core.filter.FilterManager.normalizeBannedValue;
import static org.bitcoinj.core.Utils.HEX;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

public class FilterManagerTest {

    @Test
    public void testNumericIdentifiersIgnoreAllFormatting() {
        assertEquals("1234567890", normalizeBannedValue("123-456-7890"));
        assertEquals("0123456789", normalizeBannedValue("0123 456 789"));
        assertEquals("584121234567", normalizeBannedValue("+58 412 123 45 67"));
        assertEquals("12345678903", normalizeBannedValue("1234.56.78903"));
        assertTrue(normalizeBannedValue("   ").isEmpty()); // blank values never match
        assertNotEquals(normalizeBannedValue("1234567891"), normalizeBannedValue("123-456-7890")); // distinct accounts stay distinct
    }

    @Test
    public void testNonNumericIdentifiersKeepSignificantPunctuation() {
        assertNotEquals(normalizeBannedValue("john.doe@x.com"), normalizeBannedValue("johndoe@x.com")); // distinct mailboxes stay distinct
        assertNotEquals(normalizeBannedValue("john-doe"), normalizeBannedValue("johndoe")); // distinct usernames stay distinct
        assertEquals("john.doe@x.com", normalizeBannedValue(" john.doe@x.com "));
        assertEquals("DE89370400440532013000", normalizeBannedValue("DE89 3704 0044 0532 0130 00")); // whitespace is never significant
        assertEquals("MaríaPérez", normalizeBannedValue("María Pérez")); // letters are preserved, including accents
    }

    @Test
    public void testFormattingVariantsMatchSameAccount() {
        assertTrue(normalizeBannedValue("123-456-7890").equalsIgnoreCase(normalizeBannedValue("1234567890")));
        assertTrue(normalizeBannedValue("DE89 3704 0044 0532 0130 00").equalsIgnoreCase(normalizeBannedValue("de89370400440532013000")));
        assertTrue(normalizeBannedValue("JOHN.DOE@X.COM").equalsIgnoreCase(normalizeBannedValue("john.doe@x.com")));
    }

    // ExchangeZ: owner and helper keys; only the newest owner-signed filter revokes keys

    private static final byte[] OWNER_PUB_KEY_BYTES = Sig.getPublicKeyBytes(Sig.generateKeyPair().getPublic());
    private final ECKey owner = new ECKey();
    private final ECKey helper = new ECKey();

    private FilterManager filterManager() {
        return new FilterManager(mock(P2PService.class), null, mock(User.class), mock(Preferences.class), new Config(),
                mock(ProvidersRepository.class), mock(BanFilter.class), false, false) {
            @Override
            protected List<String> getPubKeyList() {
                return List.of(HEX.encode(owner.getPubKey()), HEX.encode(helper.getPubKey()));
            }

            @Override
            protected boolean isHelperKey(String pubKeyAsHex) {
                return HEX.encode(helper.getPubKey()).equals(pubKeyAsHex);
            }
        };
    }

    private static Filter signedFilter(ECKey key, long creationDate, List<String> bannedKeys) {
        Filter unsigned = new Filter(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                false, List.of(), "", List.of(), List.of(), List.of(), List.of(), OWNER_PUB_KEY_BYTES, creationDate, null, null,
                HEX.encode(key.getPubKey()), bannedKeys, false, List.of(), new HashSet<>(), false, false);
        Sha256Hash hash = Sha256Hash.of(Filter.cloneWithoutSig(unsigned).toProtoMessage().toByteArray());
        String signature = new String(Base64.encode(key.sign(hash).encodeToDER()), StandardCharsets.UTF_8);
        return Filter.cloneWithSig(unsigned, signature);
    }

    @Test
    public void testHelperFilterCannotRevokeOwnerKey() {
        FilterManager manager = filterManager();
        String ownerKey = HEX.encode(owner.getPubKey());
        manager.onFilterAddedFromNetwork(signedFilter(owner, 1000, List.of()));
        Filter helperFilter = signedFilter(helper, 2000, List.of(ownerKey));
        manager.onFilterAddedFromNetwork(helperFilter);

        assertFalse(manager.isPrivilegedDevPubKeyBanned(ownerKey));
        assertEquals(helperFilter, manager.getFilter()); // the newer filter is still used, just not for revoking
    }

    @Test
    public void testOwnerRevokesHelperAndHelperCannotUndoIt() {
        FilterManager manager = filterManager();
        String helperKey = HEX.encode(helper.getPubKey());
        Filter ownerFilter = signedFilter(owner, 3000, List.of(helperKey));
        manager.onFilterAddedFromNetwork(ownerFilter);
        manager.onFilterAddedFromNetwork(signedFilter(helper, 4000, List.of()));

        assertTrue(manager.isPrivilegedDevPubKeyBanned(helperKey));
        assertEquals(ownerFilter, manager.getFilter());
    }

    @Test
    public void testLateOwnerRevocationReplacesTheRevokedFilterInUse() {
        FilterManager manager = filterManager();
        String helperKey = HEX.encode(helper.getPubKey());
        manager.onFilterAddedFromNetwork(signedFilter(helper, 10000, List.of()));
        Filter ownerFilter = signedFilter(owner, 9000, List.of(helperKey));
        manager.onFilterAddedFromNetwork(ownerFilter);

        assertEquals(ownerFilter, manager.getFilter());
    }

    @Test
    public void testAFilterDoesNotRevokeItsOwnSigner() {
        FilterManager manager = filterManager();
        String ownerKey = HEX.encode(owner.getPubKey());
        manager.onFilterAddedFromNetwork(signedFilter(owner, 5000, List.of(ownerKey)));

        assertFalse(manager.isPrivilegedDevPubKeyBanned(ownerKey));
    }
}
