# Fees and trade bonds

Every trade has two small **trade fees**, a refundable **trade bond** from each trader, and BitcoinZ **network fees** too small to notice. Fees and bonds are paid in BTCZ (in an [atomic swap](swaps.md), a trader can choose BTC or LTC for their bond instead, and pays their fee in the same coin).

ExchangeZ is not a company. Fees go to the arbitrators who look after trades and to the community float fund, never to a business.

## At a glance

| What | Who pays | How much | Where it goes |
| --- | --- | --- | --- |
| Fee for posting the offer | The trader who posted the offer | 0.1% (atomic swaps: nothing) | 85% to the arbitrator, 15% to the community float fund |
| Fee for taking the offer | The trader who took it | 1.5% for money (fiat), 0.5% for other crypto, 0.2% for atomic swaps | 85% to the arbitrator, 15% to the community float fund |
| Trade bond | Both traders | 15% each for crypto; for money (fiat), 30% for the buyer and 15% for the seller; at least $1 | Back to each trader when the trade completes |
| Penalty | Only a trader who backs out or cheats before the trade starts | 25% of their trade bond | 97.5% to the community float fund, 2.5% to the arbitrator |
| Network fee | Whoever sends a BitcoinZ transaction | 0.00001 BTCZ | BitcoinZ miners |

Both trade fees together are never less than **$0.05** or more than **$7** per trade. On a very small trade, the $0.05 minimum makes the fee look large as a percentage.

## Trade bonds

A trade bond is coins each trader locks in the trade's escrow as a promise to finish the trade. It is **not a fee**: you get it back in full when the trade completes.

- The buyer of a money (fiat) trade puts up more, because a bank or cash payment can be faked or reversed, while a crypto payment can be checked on its blockchain.
- In a [dispute](disputes.md), the arbitrator may give part or all of the losing trader's bond to the other trader. None of it goes to the arbitrator.
- Every trade has both bonds. There are no offers where the buyer locks nothing.

## Penalties

When you post or take an offer, you sign a payment of your set-aside coins and give it to the arbitrator as **proof of funds**. It isn't sent.

If you then spend those coins elsewhere, or walk away while the trade is being set up, the arbitrator can send that payment: 25% of your trade bond goes as a penalty, and you get the rest back. Once both bonds are in escrow, this penalty no longer applies. Honest traders never pay it.

## Example

A 1,000,000 BTCZ trade paid by bank transfer, at $0.00003 per BTCZ ($30). The seller posted the offer.

| | Seller (posted the offer) | Buyer (took the offer) |
| --- | --- | --- |
| Trade bond | 150,000 BTCZ (15%), returned | 300,000 BTCZ (30%), returned |
| Trade fee | 1,000 BTCZ (0.1%, $0.03) | 15,000 BTCZ (1.5%, $0.45) |
| Total cost | 1,000 BTCZ plus network fees | 15,000 BTCZ plus network fees |

The buyer also sends the seller $30 by bank transfer, outside ExchangeZ.

## The community float fund

The float fund supports BitcoinZ and ExchangeZ: development and upkeep, security reviews, promotion, and unexpected costs. Money leaves it only as a transfer to the BTCZ community funds or as spending approved by a BTCZ community vote. Anyone can check what it receives on the blockchain:

- BTCZ: `t1TKz2viDESNkHNUx8rnnaLUJFQVTZ6s8iv`
- BTC: `bc1qheckg0240nz5zrnj85wcnm5szmfqgs980n99fl`
- LTC: `ltc1qum972nh0t0awfmvpddepryu9v3e4lvyam67nxy`
