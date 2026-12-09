package ua.linkup.download;

/** A YouTube search result. */
public class YouTubeSong {
        public String title;
        public String videoId;
        public String author;
        public String thumbnail;
        public String album;

        public YouTubeSong(String title, String videoId, String author, String thumbnail, String album) {
            this.title = title;
            this.videoId = videoId;
            this.author = author;
            this.thumbnail = thumbnail;
            this.album = album;
        }
}
