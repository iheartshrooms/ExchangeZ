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

package haveno.core.app;

/**
 * ExchangeZ: the app's name and where its project lives, in one place. Java package names stay
 * haveno.* so fixes from upstream Haveno can still be merged.
 */
public final class AppInfo {

    public static final String NAME = "ExchangeZ";
    public static final String REPOSITORY = "https://github.com/iheartshrooms/ExchangeZ";
    public static final String ISSUES = REPOSITORY + "/issues";
    public static final String RELEASES = REPOSITORY + "/releases";
    public static final String LICENSE = REPOSITORY + "/blob/master/LICENSE";
    // the community chat; GitHub issues until a chat link is chosen
    public static final String COMMUNITY = ISSUES;
    public static final String PRICE_INDEX = NAME + " Price Index";

    private AppInfo() {
    }
}
