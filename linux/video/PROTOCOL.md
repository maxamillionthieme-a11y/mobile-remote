# How the phone and the video helper talk

The helper listens on the computer's Tailscale address, one port above wayvnc (5901).
wayvnc keeps doing touch, typing and the clipboard, and is the backup picture when there is no video.
Numbers are big-endian.

1. Helper → phone, 20 bytes: `MRV1`, then 16 random bytes (new for every connection).
2. Phone → helper, 41 bytes:
   - 32: HMAC-SHA256, key = the wayvnc password, message = the 20 bytes above
   - 1: frames a second (5 to 60)
   - 4: most kilobits a second to use (500 to 50000)
   - 2 + 2: largest width and height the phone can play
3. Helper → phone, 1 byte: `0` video follows, `1` wrong password, `2` can't record the screen, `3` busy.
4. Helper → phone until someone hangs up: FLV with one H.264 track, exactly as gpu-screen-recorder writes it.
   FLV gives the size of every frame up front, so the phone can show a frame without waiting for the next.

Rules for the helper:
- Never listen anywhere but a Tailscale address (100.64.0.0/10), and drop callers from any other address.
- Refuse to start when the password is empty.
- The password itself is never sent. The video relies on Tailscale for encryption, and the phone only opens it
  after wayvnc's certificate has been checked on the same address.
- Hang up after 5 seconds without a login. Stop the recorder as soon as the phone leaves.

The recorder command:

    gpu-screen-recorder -w screen -k h264 -c flv -bm vbr -q high -f FPS -s WxH -keyint 5 -cursor yes -v no \
      -ffmpeg-video-opts "maxrate=BITS;bufsize=BITS/10;delay=0;zerolatency=1"

`vbr` with a limit uses about 1 Mbit/s on a quiet screen. `cbr` would use the full amount all the time.
