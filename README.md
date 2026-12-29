# Tunebox

A music menu for Minecraft **Fabric 26.2**. The music plays in your browser (for example Spotify in Brave), and you see and control it in Minecraft.

Tunebox isn't made by Spotify and isn't connected to it.

## What it does

- **M** opens a small menu that you can see through
- Play, pause, next, back, and jump to another part of the song
- Your playlists on the left: copy a playlist link in Spotify, then click the green **+**
- **My files:** your own music files. Put mp3, ogg or wav files into the folder `tunebox-songs` in your Minecraft folder (next to `resourcepacks`), or click **Open folder** in the menu. One click plays a song in Minecraft. Folders in this folder work too
- **Played songs:** every one of your files that you play once stays in this list, no matter which folder it is in. It works like one long playlist: click any song, and next goes on through all of them. After a restart, the play and next keys go on there too. The small x takes a song out of the list, but not from your computer
- Folders: put songs together in your own folders. Click the folder button to make one, then "+ This song", or copy the link of a song and click "+ Copied link"
- Search: type something and press Enter twice, and it opens in Brave
- Everything that opens Brave needs a double click
- The menu closes by itself when another player comes close (16 blocks, and you can see him) or when somebody hits you. The sword button turns this on or off, and the distance is in `config/tunebox/tunebox.json`
- **Click a song to go to it:** Tunebox remembers in which order your songs came. Click one in the list on the first page, and it presses back or next for you as often as needed. `-2` means two songs back, `+3` three songs on. When you have heard a playlist once, you can go to every song in it, also after a restart. Songs without a number are from somewhere else and open in the browser with a double click. With shuffle on, the way can change
- A small box on the screen with the song. Move it or turn it off with the button at the top right of the menu
- Numpad **5** = play / pause, **6** = next song, **4** = last song. You can change all keys in the Minecraft controls

## What you need

- Windows 10 or 11
- [Fabric Loader](https://fabricmc.net/use/installer/) for Minecraft 26.2
- [Fabric API](https://modrinth.com/mod/fabric-api) for 26.2 in your `mods` folder

Tunebox uses the same thing in Windows as the media keys on a keyboard. That's why it also works with YouTube and other music. It can't start a playlist by itself (Spotify only allows that with Premium), and it doesn't change or remove ads.

## Get the jar

**Actions** tab, newest green build of "Build mod jar", download **tunebox-jar** at the bottom, unzip it, and put the jar into your `mods` folder.

Tunebox contains [JLayer](http://www.javazoom.net/javalayer/javalayer.html) (LGPL) to read mp3 files.
