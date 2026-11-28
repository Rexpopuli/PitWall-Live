# Pit Wall Live (personal edition)

The LED race display with **live timing** from F1's own live timing feed, plus optional F1 TV sign-in. For your own phone or tablet only: F1's terms limit its timing data and F1 TV accounts to personal, non-commercial use. Don't publish this build or share the APK.

## What you get

- **Live**: while a session runs, the panel shows the live order, intervals or gaps, tyres, places gained, lap count or session clock, flags, battles and race control messages, with full-screen alerts for overtakes, safety car, VSC, red flag, restarts, fastest laps and the chequered flag. It switches to Live by itself when you open the app during a session. Between sessions it counts down to the next one.
- **With F1 TV sign-in** (your F1 TV subscription): a live track map with every car, pit lane times, and the live championship ("if it ends now").
- **Between races** and **Replay** work as before, with data from the free OpenF1 service.

## Signing in with F1 TV

Open Live, tap **Sign in with F1 TV** and sign in on F1's own page. The app keeps only the access token F1 hands back, never your password. The token lasts about four to seven days. When it runs out, the panel goes back to timing only and the button asks you to sign in again.

## Build with GitHub

1. Upload everything in this folder to a GitHub repository. Drag the `app` folder in as a folder, and add `.github/workflows/build-apk.yml` with **Add file > Create new file** if the upload skips it.
2. Download **PitWallLive-apk** from the finished run in the **Actions** tab.
3. Uninstall the previous Pit Wall LED app first (each GitHub build has a different signature), then install the new APK.

## Good to know

- Live timing only works on a phone or home connection. F1 blocks its feed from cloud servers.
- 2026 cars no longer send DRS data, so DRS isn't shown.
- If F1 changes its feed, live timing can stop working until the app is updated. Replays keep working.
