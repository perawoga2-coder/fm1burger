# live_check (4.29)

Tests `RtmpClient.java` (the LIVE button's publisher) on a plain JVM against ffmpeg acting as the server.

    ffmpeg -f lavfi -i testsrc=size=640x360:rate=30 -t 6 -pix_fmt yuv420p -c:v libx264 -profile:v baseline -g 30 -threads 1 -x264-params slices=1 -f h264 v.h264
    ffmpeg -f lavfi -i sine=frequency=440:sample_rate=44100 -t 6 -ac 2 -c:a aac -f adts a.aac
    javac -d cls src/main/java/com/example/fm1burger/RtmpClient.java tools/live_check/LiveCheck.java
    ffmpeg -y -listen 1 -i rtmp://127.0.0.1:1935/live/test -c copy -f flv out.flv &
    java -cp cls LiveCheck rtmp://127.0.0.1:1935/live test v.h264 a.aac
    ffprobe -count_frames -show_entries stream=codec_name,width,height,nb_read_frames out.flv

Expected: h264 640x360 with 180 frames, aac with 260 frames. (rtmps:// is the same code over TLS; not testable here.)
