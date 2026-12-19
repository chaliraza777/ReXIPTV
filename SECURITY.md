# Security

- Never share your Xtream username/password or playlist link in an issue,
  screenshot, or log. Hide them before posting.
- Playlist logins and the playlist cache are saved on the phone encrypted
  with AndroidKeyStore AES-GCM. They are sent only to the server you added.
- Release builds are signed with the project's own signing key, which is
  kept outside this repository and provided to CI only as a secret. A
  release build without the signing secret must not be published.
- Found a security problem? Open a GitHub issue with the details needed to
  reproduce it, without any real credentials or server addresses.
