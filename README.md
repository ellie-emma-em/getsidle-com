# Sidle

**Talk to the people who are actually near you.**

Sidle is a messenger for when there is no network to fall back on. Phones talk directly over Bluetooth and local Wi‑Fi, and the ones around you carry your message onward when it steps out of range — a walkie‑talkie mesh that simply stops working once the last phone leaves. There is no account, no phone number, no server, and no internet connection.

![Sidle home screen](docs/screenshots/home.png)

## Why Sidle exists

Most messengers sit on top of a service that owns your messages, knows who you talk to, and stands between you and everyone else. Sidle removes that middleman. There is nothing to breach, no address book to scrape, no log to leak. Every message travels only by way of phones that were, at some point, within radio range of you and your recipient — and the ones that carry it see only a sealed envelope, never what is inside.

## What you can do

- **See who is around you.** A phone shows who is in range right now and drops them when they leave — no roster, no "last seen" pulled from any server.
- **Post to the open room.** Everyone nearby shares one public room anyone can read or write to. It is a public square, not a private chat.
- **Send private messages.** Write to one person at a time; the message is sealed with their key and only they can open it.
- **Stay reachable without being reachable.** Messages hop from phone to phone until they land — no account to log in, no connection to open.

![Your identity card](docs/screenshots/you-card.png)

## How it works

- **No accounts.** Your identity is a key pair that lives only on your phone — never copied, never recovered, never on any server.
- **Signed, not served.** Your name and picture are derived locally from that key, so everyone sees the same thing and nothing can be intercepted in transit.
- **No middleman delivery.** Phones relay each other's sealed messages; a relay sees only the envelope, never the message.
- **Honest about delivery.** If no one is in range to carry your message, it simply does not arrive. There is no read receipt and no promise of delivery.

## Want to build it?

Sidle is three parts in this repository: a portable, dependency‑free Java protocol core; the Android app built around it; and the site at <https://getsidle.com>. The core ships its own test suite, including a deterministic mesh simulation. For what every concept means and how it is verified, read **[ARCHITECTURE.md](ARCHITECTURE.md)**; for how the app is built and packaged, see **[android/README.md](android/README.md)**.
