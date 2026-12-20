# Downcard marketing copy

## Store description

The [English description for both stores](store/0.9.2/en-US/description.txt) and
[What's New](release-notes/0.9.2.md) ship with 0.9.2. See [how to update them](practices/release.md#write-the-whats-new-before-you-merge).

Write the way you'd invite a friend to play. Tell them how to get everyone to the same
table. Say what chips cost and what they can be used for. People can buy chip packs,
so distinguish playing for free from betting real money.

Downcard is private source. Don't promise that players can inspect the code. Bots see
the shared cards and their own hand. Avoid promises about how quickly a table will fill.

## Suggested screenshot captions

| Screen | Headline | Subhead |
|---|---|---|
| Table | Texas Hold'em with friends | Play for free with virtual chips. |
| Public tables | Join a public game | Choose a buy-in range and look for a seat. |
| Room code | Invite your friends | Send the room code to your group chat. |
| Practice | Play against bots | Practice hands leave your chip balance alone. |
| Achievements | See what you've unlocked | Tap an achievement to see how to earn it. |
| Stats | How often do you win? | Check your win rate and the hands you've played. |

## Custom product page: "Poker night with friends"

The default page sells Downcard to everyone. This one is for people who already want to play with their
own group, so it leads with the private room and drops the public-table pitch.

**Who lands here**
- The Reddit "Deal your friends in" ad (`Downcard Assets/5 Ads/Reddit/reddit-friends-*`). Point that ad
  at this page's URL instead of the default page, so the promise in the ad is the first thing they see.
- Organic search for the keywords below, once they're assigned to this page.

**Keywords**

Built in App Store Connect on 2026-10-21 as "Poker night with friends" (product page ID
`1cead2fb-484a-4392-bc69-782d50d1958d`). Keywords are picked one word at a time from the current
version's keyword field, so it has **friends** and **night**. "poker" stays on the default page on purpose.

Worth adding to the keyword field with the next version, then assigning here: private, home.

**Promotional text** (170 max)

Start a private game of Texas Hold'em and send your friends the room code. You can add bots if you have empty seats.

**Screenshot order** (all existing art from `Downcard Assets/1 App Store - iOS/`, no new design needed)

Captions are baked into the art, so the caption column is what each image already says.

| # | File | Caption already on it | Why it's here |
|---|------|-----------------------|---------------|
| 1 | duo1-left | Your table. Your crew. Your rules. | The friends promise, first thing in search results |
| 2 | duo1-right | (spread continues: room code card) | Shows how easy the invite is |
| 3 | 01-hero-left | Fun. Simple. Poker. No real money. No house. No catch. | The honest core, still visible in search |
| 4 | 02-hero-right | (spread continues: hand in play) | Real cards on the felt |
| 5 | duo2-left | Play. Win. Level up. | The fun of winning a hand against people you know |
| 6 | duo2-right | (spread continues: win and achievement) | |
| 7 | 05-practice-bots | Practice with bots. Build your game. | Answers "what if only two of us are free?" |

Uploaded resized to 1179×2556, the 6.3" slot this page asks for. The iPad slot reuses the three default
iPad shots, and the search-results asset is `search-result-3840x2560` ("Deal your friends in.").

Left out on purpose: 03-play-anyone (strangers at public tables is the opposite pitch), 04-poker-night
(says the same thing as the duo1 spread), and 06/07 (progression matters less to this visitor). Keep
spreads in adjacent slots so they join up.

**Optional caption change** (needs a re-export from the design project)
- Slot 7 reads as solo practice. For this page, "Short a player? Add a bot." with the subhead "Five bots,
  always labeled, and they can't see your cards." fits better. Ship without it if you'd rather not touch
  the art.

**How to tell if it works**
Compare this page's conversion rate in App Analytics against the default page, using Reddit ad traffic
only. Give it a couple of weeks of spend before reading anything into it.

## Instagram captions

**Invites**

Who's free for poker tonight? Start a private game in Downcard and send the code to your group chat. Link in bio.

**Practice**

Try bluffing a bot. It can see the cards on the table and its own hand, but your cards stay hidden.

**Chips**

Downcard doesn't take a cut of the pot. We sell optional chip packs, and the chips have no cash value.
