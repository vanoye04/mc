# Friend Finder 2.0

Client-side Fabric mod for Minecraft 26.3. Track friends, see them through walls, or make everyone nearby glow with a tracer.

## Commands
| Command | What it does |
|---|---|
| `/ff add <name>` / `/ff remove <name>` | Manage who may ask you for your position (saved). |
| `/ff list` | Shows friends, tracked players and everyone-mode status. |
| `/ff track <name> [name...]` | Tracks people: red glow and tracer when nearby, otherwise asks for their position. Up to 16. |
| `/ff untrack <name> [name...]` | Stops tracking those people. |
| `/ff clear` | Stops tracking everyone. |
| `/ff where <name>` | One-off position lookup. |
| `/ff everyone [radius]` | Toggles green glow and tracers on everyone within the radius (default 64, max 512). |
| `/ff everyone off` | Turns everyone mode off. |

## How position requests work
1. You track someone who is out of range. Your client whispers `Where are you? FF-REQ <you> <nonce>`.
2. If they run the mod and have you on their friend list, their client whispers back `FF-POS <them> <nonce> x y z dimension`.
3. Your client accepts the reply only if the whisper really came from that player, the nonce matches, and it arrives within 30 seconds.

Friend Finder only answers whispers, never public chat. Strangers get no reply. Position replies are sent through the server, so server staff and plugins can see them.
