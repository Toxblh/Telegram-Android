package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.text.TextPaint;
import android.view.View;
import android.view.ViewGroup;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.Bitmaps;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;

public class VideoSeekPreviewImage extends View implements NotificationCenter.NotificationCenterDelegate {
    public final static boolean IS_YOUTUBE_PREVIEWS_SUPPORTED = true;

    private boolean open;
    private boolean isQualities;
    private AnimatedFileDrawable fileDrawable;
    private long duration;
    private Uri videoUri;
    private Runnable loadRunnable;
    private Runnable progressRunnable;
    private float pendingProgress;
    private int currentPixel = -1;
    private int pixelWidth;
    private boolean ready;
    private Bitmap bitmapToRecycle;
    private Bitmap bitmapToDraw;
    private Drawable frameDrawable;

    private String frameTime;
    private int timeWidth;
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    private BitmapShader bitmapShader;
    private RectF dstR = new RectF();
    private Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private RectF bitmapRect = new RectF();
    private Matrix matrix = new Matrix();

    private VideoSeekPreviewImageDelegate delegate;

    private PhotoViewerWebView webView;
    private double lastPosition;
    private boolean isYoutube, drawStoryBoard;
    private ImageReceiver storyBoardsReceiver;
    private int ytImageX, ytImageY, ytImageWidth, ytImageHeight;
    private final Path ytPath = new Path();

    private static final class StoryBoardFrame {
        public final double pts;
        public final int left, top;
        public StoryBoardFrame(double pts, int left, int top) {
            this.pts = pts;
            this.left = left;
            this.top = top;
        }
    }

    private long storyBoardMapDocId;
    private long storyBoardPictureDocId;
    private int storyBoardFrameWidth, storyBoardFrameHeight;
    private ArrayList<StoryBoardFrame> storyBoardMap;

    private TLRPC.Document downloadingStoryboardMapDocument;
    private String downloadingStoryBoardMapFilename;
    private MessageObject storyBoardOnlyMessageObject;
    private long failedStoryBoardMapDocId;

    private Bitmap partialStoryBoard;
    private int partialStoryBoardRows;
    private long partialStoryBoardSize;
    private float partialStoryBoardProgress;
    private int storyBoardNotLoadingCount;
    private boolean decodingPartialStoryBoard;
    private Runnable partialStoryBoardRunnable;

    public interface VideoSeekPreviewImageDelegate {
        void onReady();
    }

    public VideoSeekPreviewImage(Context context, VideoSeekPreviewImageDelegate videoSeekPreviewImageDelegate) {
        super(context);
        setVisibility(INVISIBLE);

        frameDrawable = context.getResources().getDrawable(R.drawable.videopreview);
        textPaint.setTextSize(dp(13));
        textPaint.setColor(0xffffffff);

        delegate = videoSeekPreviewImageDelegate;
        storyBoardsReceiver = new ImageReceiver();
        storyBoardsReceiver.setParentView(this);
        storyBoardsReceiver.setFileLoadingPriority(FileLoader.PRIORITY_HIGH);

        storyBoardsReceiver.setDelegate((imageReceiver, set, thumb, memCache) -> {
            if (storyBoardsReceiver.hasImageLoaded()) {
                partialStoryBoard = null;
            }
            if (set || partialStoryBoard != null) {
                if (webView == null && storyBoardMap == null) {
                    return;
                }
                int viewSize = dp(150);

                if (webView != null) {
                    int imageCount = webView.getYoutubeStoryboardImageCount((int) lastPosition);
                    int rows = (int) Math.ceil(imageCount / 5f);
                    int columns = Math.min(imageCount, 5);

                    float bitmapWidth = storyBoardsReceiver.getBitmapWidth() / (float) columns;
                    float bitmapHeight = storyBoardsReceiver.getBitmapHeight() / (float) rows;

                    int imageIndex = Math.min(webView.getYoutubeStoryboardImageIndex((int) lastPosition), imageCount - 1);
                    int row = imageIndex / 5;
                    int column = imageIndex % 5;

                    ytImageX = (int) (column * bitmapWidth);
                    ytImageY = (int) (row * bitmapHeight);
                    ytImageWidth = (int) bitmapWidth;
                    ytImageHeight = (int) bitmapHeight;
                } else {
                    StoryBoardFrame frame = null;
                    for (int i = 0; i < storyBoardMap.size(); ++i) {
                        final StoryBoardFrame f = storyBoardMap.get(i);
                        final double left = i == 0 ? 0 : f.pts;
                        final double right = i == storyBoardMap.size() - 1 ? 99999999 : storyBoardMap.get(i + 1).pts;
                        if (lastPosition >= left && lastPosition <= right) {
                            frame = f;
                            break;
                        }
                    }
                    if (frame != null && !storyBoardsReceiver.hasImageLoaded() && frame.top + storyBoardFrameHeight > partialStoryBoardRows) {
                        if (isStoryBoardOnly()) {
                            setVisibility(INVISIBLE);
                        }
                        return;
                    }
                    if (frame != null) {
                        ytImageX = frame.left;
                        ytImageY = frame.top;
                        ytImageWidth = storyBoardFrameWidth;
                        ytImageHeight = storyBoardFrameHeight;
                    } else return;
                }

                drawStoryBoard = true;
                float aspect = (float) ytImageWidth / ytImageHeight;
                int viewWidth;
                int viewHeight;
                if (aspect > 1.0f) {
                    viewWidth = viewSize;
                    viewHeight = (int) (viewSize / aspect);
                } else {
                    viewHeight = viewSize;
                    viewWidth = (int) (viewSize * aspect);
                }
                ViewGroup.LayoutParams layoutParams = getLayoutParams();
                if (getVisibility() != VISIBLE || layoutParams.width != viewWidth || layoutParams.height != viewHeight) {
                    layoutParams.width = viewWidth;
                    layoutParams.height = viewHeight;
                    setVisibility(VISIBLE);
                    requestLayout();
                }
            }
        });
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        storyBoardsReceiver.onAttachedToWindow();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        storyBoardsReceiver.onDetachedFromWindow();
    }

    public void setProgressForYouTube(PhotoViewerWebView webView, float progress, int w) {
        this.webView = webView;
        isYoutube = true;
        if (storyBoardMapDocId != 0) {
            storyBoardMapDocId = 0;
            downloadingStoryBoardMapFilename = null;
            downloadingStoryboardMapDocument = null;
            storyBoardMap = null;
            listen(-1);
        }

        if (w != 0) {
            pixelWidth = w;
            int pixel = (int) (w * progress) / 5;
            if (currentPixel == pixel) {
                return;
            }
            currentPixel = pixel;
        }
        long time = (long) (webView.getVideoDuration() * progress);
        frameTime = AndroidUtilities.formatShortDuration((int) (time / 1000));
        timeWidth = (int) Math.ceil(textPaint.measureText(frameTime));
        invalidate();

        if (progressRunnable != null) {
            Utilities.globalQueue.cancelRunnable(progressRunnable);
        }

        lastPosition = progress * webView.getVideoDuration() / 1000.0;
        String url = webView.getYoutubeStoryboard((int) lastPosition);
        if (url != null) {
            storyBoardsReceiver.setImage(url, null, null, null, 0);
        }
    }

    public void setProgress(MessageObject messageObject, float progress, int w) {
        webView = null;
        isYoutube = false;

        boolean usingStoryboard = false;
        if (storyBoardMap != null) {
            TLRPC.Document pictureDocument = findDocumentById(messageObject, storyBoardPictureDocId);
            if (pictureDocument != null) {
                usingStoryboard = true;
                lastPosition = progress * duration / 1000.0;
                drawStoryBoard = false;
                storyBoardsReceiver.setCurrentAccount(messageObject.currentAccount);
                storyBoardsReceiver.setImage(ImageLocation.getForDocument(pictureDocument), null, null, null, messageObject, 0);
            } else {
                storyBoardsReceiver.setImageBitmap((Drawable) null);
            }
        } else {
            storyBoardsReceiver.setImageBitmap((Drawable) null);
        }
        if (usingStoryboard && !storyBoardsReceiver.hasImageLoaded()) {
            // the frame can be in the loaded part of the picture, otherwise it is taken from the video file if there is one
            usingStoryboard = drawStoryBoard;
            partialStoryBoardProgress = progress;
            loadPartialStoryBoard(messageObject, storyBoardMap);
        }
        drawStoryBoard = usingStoryboard;

        if (w != 0) {
            pixelWidth = w;
            int pixel = (int) (w * progress) / 5;
            if (currentPixel == pixel) {
                return;
            }
            currentPixel = pixel;
        }
        long time = (long) (duration * progress);
        frameTime = AndroidUtilities.formatShortDuration((int) (time / 1000));
        timeWidth = (int) Math.ceil(textPaint.measureText(frameTime));
        invalidate();

        if (progressRunnable != null) {
            Utilities.globalQueue.cancelRunnable(progressRunnable);
        }
        if (usingStoryboard) return;
        if (isStoryBoardOnly()) {
            pendingProgress = progress;
            return;
        }
        AnimatedFileDrawable file = fileDrawable;
        if (file != null) {
            file.resetStream(false);
        }
        final Uri frameUri = videoUri;
        Utilities.globalQueue.postRunnable(progressRunnable = () -> {
            if (fileDrawable == null) {
                pendingProgress = progress;
                return;
            }
            final int bitmapSize = Math.max(200, dp(100));
            Bitmap bitmap = fileDrawable.getFrameAtTime(time, false);
//            final long resultedTime = fileDrawable.getProgressMs();
//            if (Math.abs(time - resultedTime) > Math.max(1500, 0.10f * duration)) {
//                bitmap = fileDrawable.getFrameAtTime(time, true);
//            }
            if (bitmap != null) {
                int width = bitmap.getWidth();
                int height = bitmap.getHeight();

                if (width > height) {
                    float scale = width / (float) bitmapSize;
                    width = bitmapSize;
                    height /= scale;
                } else {
                    float scale = height / (float) bitmapSize;
                    height = bitmapSize;
                    width /= scale;
                }
                try {
                    Bitmap backgroundBitmap = Bitmaps.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                    dstR.set(0, 0, width, height);
                    Canvas canvas = new Canvas(backgroundBitmap);
                    canvas.drawBitmap(bitmap, null, dstR, paint);
                    canvas.setBitmap(null);
                    bitmap = backgroundBitmap;
                } catch (Throwable ignore) {
                    bitmap = null;
                }
            }
            Bitmap bitmapFinal = bitmap;
            AndroidUtilities.runOnUIThread(() -> {
                if (frameUri != videoUri) {
                    return;
                }
                if (bitmapFinal != null) {
                    if (bitmapToDraw != null) {
                        if (bitmapToRecycle != null) {
                            bitmapToRecycle.recycle();
                        }
                        bitmapToRecycle = bitmapToDraw;
                    }
                    bitmapToDraw = bitmapFinal;
                    bitmapShader = new BitmapShader(bitmapToDraw, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    bitmapShader.setLocalMatrix(matrix);
                    bitmapPaint.setShader(bitmapShader);
                    invalidate();
                    final int viewSize = dp(150);
                    final float bitmapWidth = bitmapFinal.getWidth();
                    final float bitmapHeight = bitmapFinal.getHeight();
                    final float aspect = bitmapWidth / bitmapHeight;
                    final int viewWidth;
                    final int viewHeight;
                    if (aspect > 1.0f) {
                        viewWidth = viewSize;
                        viewHeight = (int) (viewSize / aspect);
                    } else {
                        viewHeight = viewSize;
                        viewWidth = (int) (viewSize * aspect);
                    }
                    ViewGroup.LayoutParams layoutParams = getLayoutParams();
                    if (getVisibility() != VISIBLE || layoutParams.width != viewWidth || layoutParams.height != viewHeight) {
                        layoutParams.width = viewWidth;
                        layoutParams.height = viewHeight;
                        setVisibility(VISIBLE);
                        requestLayout();
                    }
                }
                progressRunnable = null;
            });
        });
    }

    private static final boolean FORCE_STORYBOARD_EVEN_ON_CACHED = true;
    public void open(MessageObject messageObject, VideoPlayer videoPlayer) {
        if (videoPlayer == null) return;
        if (isStoryBoardOnly() && openStoryBoardOnly(messageObject)) {
            // keeps the storyboard when the video gets downloaded, reopening would hide the preview under the finger
            return;
        }
        final boolean isCached;
        if (videoPlayer.getQualitiesCount() > 0) {
            VideoPlayer.VideoUri suitableUri = null;
            for (int i = 0; i < videoPlayer.getQualitiesCount(); ++i) {
                final VideoPlayer.Quality q = videoPlayer.getQuality(i);
                for (final VideoPlayer.VideoUri uri : q.uris) {
                    if (suitableUri == null || !suitableUri.isCached() && uri.isCached() || (suitableUri.isCached() == uri.isCached()) && uri.width * uri.height < suitableUri.width * suitableUri.height) {
                        suitableUri = uri;
                    }
                }
            }
            if (suitableUri != null && !suitableUri.isCached()) {
                final VideoPlayer.Quality q = videoPlayer.getCurrentQuality();
                if (q != null) {
                    suitableUri = q.getDownloadUri();
                }
            }
            if (suitableUri != null && !suitableUri.isCached()) {
                if (openStoryBoardOnly(messageObject)) {
                    return;
                }
                // TODO
                close();
                return;
            }
            isCached = suitableUri == null || suitableUri.isCached();
            open(messageObject, suitableUri);
        } else {
            final Uri uri = videoPlayer.getCurrentUri();
            isCached = uri != null && "file".equalsIgnoreCase(uri.getScheme());
            if (uri != null && !isCached && openStoryBoardOnly(messageObject)) {
                return;
            }
            open(messageObject, uri);
        }

        final TLRPC.Document storyboardMapDocument = findDocumentByMimeType(messageObject, "application/x-tgstoryboardmap");
        final long storyBoardMapDocId = (!FORCE_STORYBOARD_EVEN_ON_CACHED && isCached) || storyboardMapDocument == null ? 0 : storyboardMapDocument.id;
        if (this.storyBoardMapDocId != storyBoardMapDocId) {
            this.storyBoardMapDocId = storyBoardMapDocId;
            storyBoardMap = null;
            if ((FORCE_STORYBOARD_EVEN_ON_CACHED || !isCached) && storyboardMapDocument != null) {
                File file = FileLoader.getInstance(messageObject.currentAccount).getPathToAttach(storyboardMapDocument);
                if (file != null && file.exists()) {
                    downloadingStoryBoardMapFilename = null;
                    downloadingStoryboardMapDocument = null;
                    listen(-1);
                    parseStoryBoardMap(file);
                } else {
                    final String filename = FileLoader.getAttachFileName(storyboardMapDocument);
                    downloadingStoryBoardMapFilename = filename;
                    downloadingStoryboardMapDocument = storyboardMapDocument;
                    listen(messageObject.currentAccount);
                    FileLoader.getInstance(messageObject.currentAccount).loadFile(storyboardMapDocument, messageObject, FileLoader.PRIORITY_NORMAL_UP, 0);
                }
            } else {
                downloadingStoryBoardMapFilename = null;
                downloadingStoryboardMapDocument = null;
                listen(-1);
                parseStoryBoardMap(null);
            }
        }
    }

    /**
     * The video is not downloaded yet: takes preview frames only from the storyboard picture prepared
     * by the server, without opening the video itself.
     */
    private boolean openStoryBoardOnly(MessageObject messageObject) {
        final TLRPC.Document storyboardMapDocument = findDocumentByMimeType(messageObject, "application/x-tgstoryboardmap");
        if (storyboardMapDocument == null || storyboardMapDocument.id == failedStoryBoardMapDocId) {
            return false;
        }
        if (isStoryBoardOnly() && storyBoardMapDocId == storyboardMapDocument.id) {
            return true;
        }
        close();
        duration = (long) (messageObject.getDuration() * 1000);
        storyBoardMapDocId = storyboardMapDocument.id;
        storyBoardOnlyMessageObject = messageObject;
        final File file = FileLoader.getInstance(messageObject.currentAccount).getPathToAttach(storyboardMapDocument);
        if (file != null && file.exists()) {
            parseStoryBoardMap(file);
            onStoryBoardMapLoaded();
        } else {
            downloadingStoryBoardMapFilename = FileLoader.getAttachFileName(storyboardMapDocument);
            downloadingStoryboardMapDocument = storyboardMapDocument;
            listen(messageObject.currentAccount);
            FileLoader.getInstance(messageObject.currentAccount).loadFile(storyboardMapDocument, messageObject, FileLoader.PRIORITY_HIGH, 0);
        }
        return true;
    }

    /**
     * The storyboard is a baseline JPEG, its rows are stored from top to bottom, and frames are placed
     * there in order of time: frames in the loaded beginning of the file can be shown before the rest is loaded.
     */
    private void loadPartialStoryBoard(MessageObject messageObject, ArrayList<StoryBoardFrame> map) {
        if (partialStoryBoardRunnable != null || decodingPartialStoryBoard) {
            return;
        }
        AndroidUtilities.runOnUIThread(partialStoryBoardRunnable = () -> {
            partialStoryBoardRunnable = null;
            final TLRPC.Document document = findDocumentById(messageObject, storyBoardPictureDocId);
            if (map != storyBoardMap || document == null || storyBoardsReceiver.hasImageLoaded()) {
                return;
            }
            final String filename = FileLoader.getAttachFileName(document);
            final boolean loading = FileLoader.getInstance(messageObject.currentAccount).isLoadingFile(filename);
            if (!loading && FileLoader.getInstance(messageObject.currentAccount).getPathToAttach(document, true).exists()) {
                // loaded, the receiver is decoding it
                return;
            }
            if (!loading && ++storyBoardNotLoadingCount % 10 == 0) {
                // loading has failed, and the receiver doesn't repeat it for the same image
                if (storyBoardNotLoadingCount <= 30) {
                    storyBoardsReceiver.setImageBitmap((Drawable) null);
                    setProgress(messageObject, partialStoryBoardProgress, 0);
                } else if (isStoryBoardOnly()) {
                    // next open() call will try again
                    close();
                }
                return;
            }
            final long size = (long) (FileLoader.getInstance(messageObject.currentAccount).getBufferedProgressFromPosition(0, filename) * document.size);
            if (size <= partialStoryBoardSize) {
                loadPartialStoryBoard(messageObject, map);
                return;
            }
            partialStoryBoardSize = size;
            decodingPartialStoryBoard = true;
            Utilities.globalQueue.postRunnable(() -> {
                Bitmap bitmap = null;
                int rows = 0;
                try (RandomAccessFile file = new RandomAccessFile(new File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE), document.dc_id + "_" + document.id + ".temp"), "r")) {
                    final byte[] data = new byte[(int) size];
                    file.readFully(data);
                    bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);
                    if (bitmap != null) {
                        bitmap.setDensity(Bitmap.DENSITY_NONE);
                        // rows that are not loaded yet are transparent or black, depending on the Android version
                        final int width = bitmap.getWidth();
                        final int[] emptyRow = new int[width];
                        final int[] row = new int[width];
                        rows = bitmap.getHeight();
                        bitmap.getPixels(emptyRow, 0, width, 0, rows - 1, width, 1);
                        do {
                            rows--;
                            bitmap.getPixels(row, 0, width, 0, rows, width, 1);
                        } while (rows > 0 && Arrays.equals(row, emptyRow));
                        // the last loaded block is blended with the missing one
                        rows -= 16;
                    }
                } catch (Throwable e) {
                    FileLog.e(e);
                }
                final Bitmap finalBitmap = bitmap;
                final int finalRows = rows;
                AndroidUtilities.runOnUIThread(() -> {
                    if (map != storyBoardMap) {
                        return;
                    }
                    decodingPartialStoryBoard = false;
                    if (storyBoardsReceiver.hasImageLoaded()) {
                        return;
                    }
                    if (finalBitmap != null && finalRows > partialStoryBoardRows) {
                        partialStoryBoard = finalBitmap;
                        partialStoryBoardRows = finalRows;
                        setProgress(messageObject, partialStoryBoardProgress, 0);
                    }
                    loadPartialStoryBoard(messageObject, map);
                });
            });
        }, 100);
    }

    private boolean isStoryBoardOnly() {
        return storyBoardMapDocId != 0 && videoUri == null;
    }

    private void onStoryBoardMapLoaded() {
        if (!isStoryBoardOnly()) {
            return;
        }
        final MessageObject messageObject = storyBoardOnlyMessageObject;
        if (messageObject == null || storyBoardMap == null || storyBoardMap.isEmpty() || storyBoardFrameWidth <= 0 || storyBoardFrameHeight <= 0 || findDocumentById(messageObject, storyBoardPictureDocId) == null) {
            // next open() call will fall back to reading frames from the video
            failedStoryBoardMapDocId = storyBoardMapDocId;
            close();
            return;
        }
        open = true;
        ready = true;
        currentPixel = -1;
        // starts loading the picture right away, so that it is ready before the user starts seeking
        setProgress(messageObject, pendingProgress, pixelWidth);
        pendingProgress = 0.0f;
        delegate.onReady();
    }

    private int listeningCurrentAccount = -1;
    private void listen(int account) {
        if (listeningCurrentAccount == account) return;
        if (account == -1) {
            NotificationCenter.getInstance(listeningCurrentAccount).removeObserver(this, NotificationCenter.fileLoaded);
            NotificationCenter.getInstance(listeningCurrentAccount).removeObserver(this, NotificationCenter.fileLoadFailed);
        } else {
            NotificationCenter.getInstance(account).addWeakObserver(this, NotificationCenter.fileLoaded);
            NotificationCenter.getInstance(account).addWeakObserver(this, NotificationCenter.fileLoadFailed);
        }
        listeningCurrentAccount = account;
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.fileLoaded) {
            final String location = (String) args[0];
            if (location.equals(downloadingStoryBoardMapFilename)) {
                File file = FileLoader.getInstance(account).getPathToAttach(downloadingStoryboardMapDocument);
                if (file != null && file.exists()) {
                    parseStoryBoardMap(file);
                }
                downloadingStoryBoardMapFilename = null;
                downloadingStoryboardMapDocument = null;
                listen(-1);
                onStoryBoardMapLoaded();
            }
        } else if (id == NotificationCenter.fileLoadFailed) {
            final String location = (String) args[0];
            if (location.equals(downloadingStoryBoardMapFilename)) {
                downloadingStoryBoardMapFilename = null;
                downloadingStoryboardMapDocument = null;
                listen(-1);
                if (isStoryBoardOnly()) {
                    // next open() call will try again
                    close();
                }
            }
        }
    }

    public void parseStoryBoardMap(File file) {
        if (file == null) {
            storyBoardMap = null;
            return;
        }
        try {
            RandomAccessFile ram = new RandomAccessFile(file, "r");

            long picId = 0;
            int frameWidth = 0;
            int frameHeight = 0;
            final ArrayList<StoryBoardFrame> frames = new ArrayList<>();

            String line;
            while ((line = ram.readLine()) != null) {
                if (line.startsWith("file=mtproto:")) {
                    picId = Long.parseLong(line.substring(13));
                } else if (line.startsWith("frame_width=")) {
                    frameWidth = Integer.parseInt(line.substring(12));
                } else if (line.startsWith("frame_height=")) {
                    frameHeight = Integer.parseInt(line.substring(13));
                } else {
                    String[] parts = line.split(",");
                    if (parts.length == 3) {
                        frames.add(new StoryBoardFrame(Double.parseDouble(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])));
                    }
                }
            }
            Collections.sort(frames, Comparator.comparingDouble(o -> o.pts));

            storyBoardPictureDocId = picId;
            storyBoardFrameWidth = frameWidth;
            storyBoardFrameHeight = frameHeight;
            storyBoardMap = frames;

        } catch (Exception e) {
            FileLog.e(e);
            storyBoardMap = null;
        }
    }

    public void open(MessageObject messageObject, VideoPlayer.VideoUri qualityUri) {
        if (qualityUri == null) return;
        if (qualityUri.uri.equals(videoUri)) return;
        if (open) {
            close();
        }
        isQualities = true;
        videoUri = qualityUri.uri;
        Utilities.globalQueue.postRunnable(loadRunnable = () -> {
            if (qualityUri.isCached()) {
                fileDrawable = new AnimatedFileDrawable(new File(qualityUri.uri.getPath()), true, 0, 0, null, null, null, 0, 0, true, null);
            } else {
                int currentAccount = UserConfig.selectedAccount;
                try {
                    currentAccount = Utilities.parseInt(qualityUri.uri.getQueryParameter("account"));
                } catch (Exception e) {
                    FileLog.e(e);
                }
                Object parentObject = null;
                try {
                    parentObject = FileLoader.getInstance(currentAccount).getParentObject(Utilities.parseInt(qualityUri.uri.getQueryParameter("rid")));
                } catch (Exception e) {
                    FileLog.e(e);
                }
                final TLRPC.Document document = qualityUri.document;
                String path;
                final String name = FileLoader.getAttachFileName(document);
                if (FileLoader.getInstance(currentAccount).isLoadingFile(name)) {
                    path = new File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE), document.dc_id + "_" + document.id + ".temp").getAbsolutePath();
                } else {
                    path = FileLoader.getInstance(currentAccount).getPathToAttach(document, false).getAbsolutePath();
                }

                fileDrawable = new AnimatedFileDrawable(new File(path), true, document.size, FileLoader.PRIORITY_NORMAL, document, null, parentObject, 0, currentAccount, true, null);
            }
            if (!qualityUri.uri.equals(videoUri)) {
                return;
            }
            duration = fileDrawable.getDurationMs();
            if (pendingProgress != 0.0f) {
                setProgress(messageObject, pendingProgress, pixelWidth);
                pendingProgress = 0.0f;
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (!qualityUri.uri.equals(videoUri)) {
                    return;
                }
                open = true;
                loadRunnable = null;
                if (fileDrawable != null) {
                    ready = true;
                    delegate.onReady();
                }
            });
        });
    }

    public void open(MessageObject messageObject, Uri uri) {
        if (uri == null || uri.equals(videoUri)) {
            return;
        }
        if (open) {
            close();
        }
        isQualities = false;
        videoUri = uri;
        Utilities.globalQueue.postRunnable(loadRunnable = () -> {
            String scheme = uri.getScheme();
            String path;
            if ("tg".equals(scheme)) {
                int currentAccount = Utilities.parseInt(uri.getQueryParameter("account"));
                final Object parentObject = FileLoader.getInstance(currentAccount).getParentObject(Utilities.parseInt(uri.getQueryParameter("rid")));
                final TLRPC.TL_document document = new TLRPC.TL_document();
                document.access_hash = Utilities.parseLong(uri.getQueryParameter("hash"));
                document.id = Utilities.parseLong(uri.getQueryParameter("id"));
                document.size = Utilities.parseLong(uri.getQueryParameter("size"));
                document.dc_id = Utilities.parseInt(uri.getQueryParameter("dc"));
                document.mime_type = uri.getQueryParameter("mime");
                document.file_reference = Utilities.hexToBytes(uri.getQueryParameter("reference"));
                final TLRPC.TL_documentAttributeFilename filename = new TLRPC.TL_documentAttributeFilename();
                filename.file_name = uri.getQueryParameter("name");
                document.attributes.add(filename);
                document.attributes.add(new TLRPC.TL_documentAttributeVideo());
                final String name = FileLoader.getAttachFileName(document);
                if (FileLoader.getInstance(currentAccount).isLoadingFile(name)) {
                    path = new File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE), document.dc_id + "_" + document.id + ".temp").getAbsolutePath();
                } else {
                    path = FileLoader.getInstance(currentAccount).getPathToAttach(document, false).getAbsolutePath();
                }
                fileDrawable = new AnimatedFileDrawable(new File(path), true, document.size, FileLoader.PRIORITY_NORMAL, document, null, parentObject, 0, currentAccount, true, null);
            } else {
                path = uri.getPath();
                fileDrawable = new AnimatedFileDrawable(new File(path), true, 0, 0, null, null, null, 0, 0, true, null);
            }
            if (!uri.equals(videoUri)) {
                return;
            }
            duration = fileDrawable.getDurationMs();
            if (pendingProgress != 0.0f) {
                setProgress(messageObject, pendingProgress, pixelWidth);
                pendingProgress = 0.0f;
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (!uri.equals(videoUri)) {
                    return;
                }
                open = true;
                loadRunnable = null;
                if (fileDrawable != null) {
                    ready = true;
                    delegate.onReady();
                }
            });
        });
    }

    public static TLRPC.Document findDocumentByMimeType(MessageObject messageObject, final String mimeType) {
        final TLRPC.MessageMedia media = MessageObject.getMedia(messageObject);
        if (media == null) return null;
        if (media.document != null && mimeType.equalsIgnoreCase(media.document.mime_type))
            return media.document;
        for (TLRPC.Document document : media.alt_documents) {
            if (mimeType.equalsIgnoreCase(document.mime_type)) {
                return document;
            }
        }
        return null;
    }

    public static TLRPC.Document findDocumentById(MessageObject messageObject, final long id) {
        final TLRPC.MessageMedia media = MessageObject.getMedia(messageObject);
        if (media == null) return null;
        if (media.document != null && media.document.id == id)
            return media.document;
        for (TLRPC.Document document : media.alt_documents) {
            if (document.id == id) {
                return document;
            }
        }
        return null;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        setPivotY(getMeasuredHeight());
    }

    public boolean isReady() {
        return ready;
    }

    public boolean isOpen() {
        return open;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (bitmapToRecycle != null) {
            bitmapToRecycle.recycle();
            bitmapToRecycle = null;
        }
        if (drawStoryBoard) {
            canvas.save();
            ytPath.rewind();
            AndroidUtilities.rectTmp.set(0, 0, getMeasuredWidth(), getMeasuredHeight());
            ytPath.addRoundRect(AndroidUtilities.rectTmp, dp(6), dp(6), Path.Direction.CW);
            canvas.clipPath(ytPath);

            canvas.scale((float) getWidth() / ytImageWidth, (float) getHeight() / ytImageHeight);
            canvas.translate(-ytImageX, -ytImageY);
            storyBoardsReceiver.setImageCoords(0, 0, storyBoardsReceiver.getBitmapWidth(), storyBoardsReceiver.getBitmapHeight());
            if (partialStoryBoard != null && !storyBoardsReceiver.hasImageLoaded()) {
                canvas.drawBitmap(partialStoryBoard, 0, 0, paint);
            } else {
                storyBoardsReceiver.draw(canvas);
            }
            canvas.restore();

            frameDrawable.setBounds(0, 0, getMeasuredWidth(), getMeasuredHeight());
            frameDrawable.draw(canvas);

            canvas.drawText(frameTime, (getMeasuredWidth() - timeWidth) / 2f, getMeasuredHeight() - dp(9), textPaint);
        } else if (bitmapToDraw != null && bitmapShader != null) {
            matrix.reset();
            float scale = getMeasuredWidth() / (float) bitmapToDraw.getWidth();
            matrix.preScale(scale, scale);
            // the shader keeps a copy of the matrix, so the scale for the current size has to be set again
            bitmapShader.setLocalMatrix(matrix);
            bitmapRect.set(0, 0, getMeasuredWidth(), getMeasuredHeight());
            canvas.drawRoundRect(bitmapRect, dp(6), dp(6), bitmapPaint);
            frameDrawable.setBounds(0, 0, getMeasuredWidth(), getMeasuredHeight());
            frameDrawable.draw(canvas);

            canvas.drawText(frameTime, (getMeasuredWidth() - timeWidth) / 2f, getMeasuredHeight() - dp(9), textPaint);
        }
    }

    public void close() {
        if (loadRunnable != null) {
            Utilities.globalQueue.cancelRunnable(loadRunnable);
            loadRunnable = null;
        }
        if (progressRunnable != null) {
            Utilities.globalQueue.cancelRunnable(progressRunnable);
            progressRunnable = null;
        }
        AnimatedFileDrawable drawable = fileDrawable;
        if (drawable != null) {
            drawable.resetStream(true);
        }
        pendingProgress = 0.0f;
        Utilities.globalQueue.postRunnable(() -> {
            if (fileDrawable != null) {
                fileDrawable.recycle();
                fileDrawable = null;
            }
        });
        setVisibility(INVISIBLE);
        /*if (bitmapToDraw != null) {
            if (bitmapToRecycle != null) {
                bitmapToRecycle.recycle();
            }
            bitmapToRecycle = bitmapToDraw;
        }*/
        bitmapToDraw = null;
        bitmapShader = null;
        invalidate();

        currentPixel = -1;
        videoUri = null;
        ready = false;
        open = false;
        storyBoardOnlyMessageObject = null;
        AndroidUtilities.cancelRunOnUIThread(partialStoryBoardRunnable);
        partialStoryBoardRunnable = null;
        partialStoryBoard = null;
        partialStoryBoardRows = 0;
        partialStoryBoardSize = 0;
        storyBoardNotLoadingCount = 0;
        decodingPartialStoryBoard = false;
        storyBoardsReceiver.setImageBitmap((Drawable) null);

        if (storyBoardMapDocId != 0) {
            storyBoardMapDocId = 0;
            downloadingStoryBoardMapFilename = null;
            downloadingStoryboardMapDocument = null;
            storyBoardMap = null;
            listen(-1);
        }
    }
}
