package net.kdt.pojavlaunch;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelCopy;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;

import net.kdt.pojavlaunch.plugins.FFmpegPlugin;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class GameplayRecorder {
    private static final String TAG = "GameplayRecorder";
    private static final int FRAME_RATE = 30;
    private static final int SAMPLE_RATE = 48000;

    public interface Listener {
        void onRecordingFinished(@NonNull Uri videoUri);
        void onRecordingError(@NonNull Throwable error);
    }

    private final Context context;
    private final MinecraftGLSurface gameSurface;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable frameTick = this::captureFrame;
    private final MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
        @Override
        public void onStop() {
            stopRecording(true);
        }
    };

    private volatile boolean recording;
    private volatile boolean stopping;
    private volatile boolean audioCapturing;
    private volatile Throwable recordingFailure;
    private boolean framePending;
    private MediaProjection mediaProjection;
    private AudioRecord gameAudioRecord;
    private Thread gameAudioThread;
    private MediaRecorder microphoneRecorder;
    private Process videoProcess;
    private Thread processOutputThread;
    private OutputStream videoInput;
    private PcmWavWriter gameAudioFile;
    private ExecutorService frameWriter;
    private Bitmap frameBitmap;
    private int[] pixels;
    private byte[] rgba;
    private int frameWidth;
    private int frameHeight;
    private File workDirectory;
    private File videoOnlyFile;
    private File microphoneFile;
    private File gameAudioFilePath;
    private File finalVideoFile;

    public GameplayRecorder(Context context, MinecraftGLSurface gameSurface, Listener listener) {
        this.context = context.getApplicationContext();
        this.gameSurface = gameSurface;
        this.listener = listener;
    }

    public void startRecording(int resultCode, Intent permissionData) throws IOException {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw new IOException("Game audio recording requires Android 10 or later.");
        }
        if (recording || stopping) throw new IllegalStateException("A gameplay recording is already active.");
        recordingFailure = null;

        FFmpegPlugin.discover(context);
        if (!FFmpegPlugin.isAvailable) {
            throw new IOException("Install a compatible JG Launcher FFmpeg plugin to record gameplay.");
        }

        View surface = gameSurface.getGameSurface();
        if (surface == null || surface.getWidth() <= 0 || surface.getHeight() <= 0) {
            throw new IOException("The gameplay surface is not ready for recording.");
        }
        frameWidth = surface.getWidth();
        frameHeight = surface.getHeight();
        frameBitmap = Bitmap.createBitmap(frameWidth, frameHeight, Bitmap.Config.ARGB_8888);
        pixels = new int[frameWidth * frameHeight];
        rgba = new byte[frameWidth * frameHeight * 4];

        try {
            MediaProjectionManager projectionManager =
                    (MediaProjectionManager) context.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (projectionManager == null) throw new IOException("Screen-capture service is unavailable.");
            mediaProjection = projectionManager.getMediaProjection(resultCode, permissionData);
            if (mediaProjection == null) throw new IOException("Screen-capture permission was not granted.");
            mediaProjection.registerCallback(projectionCallback, mainHandler);

            createWorkFiles();
            startMicrophoneRecording();
            startGameAudioCapture();
            startVideoEncoding();
            frameWriter = Executors.newSingleThreadExecutor();
            audioCapturing = true;
            gameAudioThread.start();
            recording = true;
            mainHandler.post(frameTick);
        } catch (Exception e) {
            cleanupAfterStartFailure();
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("Could not start gameplay recording.", e);
        }
    }

    public void stopRecording() {
        stopRecording(false);
    }

    private void stopRecording(boolean projectionStopped) {
        if (!recording || stopping) return;
        recording = false;
        stopping = true;
        audioCapturing = false;
        mainHandler.removeCallbacks(frameTick);

        if (mediaProjection != null) {
            mediaProjection.unregisterCallback(projectionCallback);
            if (!projectionStopped) mediaProjection.stop();
            mediaProjection = null;
        }

        ExecutorService writer = frameWriter;
        if (writer == null) {
            finishRecording();
        } else {
            writer.execute(this::finishRecording);
        }
    }

    private void captureFrame() {
        if (!recording || framePending) return;
        framePending = true;

        View surface = gameSurface.getGameSurface();
        if (surface instanceof SurfaceView) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                framePending = false;
                failRecording(new IOException("Gameplay surface capture requires Android 7.0 or later."));
                return;
            }
            PixelCopy.request((SurfaceView) surface, frameBitmap, result -> {
                if (result == PixelCopy.SUCCESS) {
                    submitFrame();
                } else {
                    framePending = false;
                    if (recording) mainHandler.postDelayed(frameTick, 100);
                }
            }, mainHandler);
        } else if (surface instanceof TextureView) {
            Bitmap copied = ((TextureView) surface).getBitmap(frameBitmap);
            if (copied == null) {
                framePending = false;
                mainHandler.postDelayed(frameTick, 100);
            } else {
                submitFrame();
            }
        } else {
            framePending = false;
            failRecording(new IOException("This renderer does not expose a capturable gameplay surface."));
        }
    }

    private void submitFrame() {
        ExecutorService writer = frameWriter;
        if (writer == null || writer.isShutdown()) {
            framePending = false;
            return;
        }
        writer.execute(() -> {
            try {
                frameBitmap.getPixels(pixels, 0, frameWidth, 0, 0, frameWidth, frameHeight);
                for (int i = 0, byteIndex = 0; i < pixels.length; i++, byteIndex += 4) {
                    int color = pixels[i];
                    rgba[byteIndex] = (byte) ((color >> 16) & 0xff);
                    rgba[byteIndex + 1] = (byte) ((color >> 8) & 0xff);
                    rgba[byteIndex + 2] = (byte) (color & 0xff);
                    rgba[byteIndex + 3] = (byte) ((color >> 24) & 0xff);
                }
                OutputStream input = videoInput;
                if (input == null || !recording) return;
                input.write(rgba);
            } catch (IOException | RuntimeException e) {
                mainHandler.post(() -> failRecording(e));
            } finally {
                mainHandler.post(() -> {
                    framePending = false;
                    if (recording) mainHandler.postDelayed(frameTick, 1000 / FRAME_RATE);
                });
            }
        });
    }

    private void createWorkFiles() throws IOException {
        workDirectory = new File(context.getCacheDir(), "gameplay-recordings");
        if (!workDirectory.isDirectory() && !workDirectory.mkdirs()) {
            throw new IOException("Unable to create the gameplay recording folder.");
        }
        String baseName = String.format(Locale.US, "jg-gameplay-%d", System.currentTimeMillis());
        videoOnlyFile = new File(workDirectory, baseName + "-video.mp4");
        microphoneFile = new File(workDirectory, baseName + "-mic.m4a");
        gameAudioFilePath = new File(workDirectory, baseName + "-game.wav");
        finalVideoFile = new File(workDirectory, baseName + ".mp4");
        gameAudioFile = new PcmWavWriter(gameAudioFilePath, SAMPLE_RATE, 2);
    }

    private void startMicrophoneRecording() throws IOException {
        microphoneRecorder = new MediaRecorder();
        try {
            microphoneRecorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            microphoneRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            microphoneRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            microphoneRecorder.setAudioSamplingRate(SAMPLE_RATE);
            microphoneRecorder.setAudioEncodingBitRate(128000);
            microphoneRecorder.setOutputFile(microphoneFile.getAbsolutePath());
            microphoneRecorder.prepare();
            microphoneRecorder.start();
        } catch (RuntimeException | IOException e) {
            microphoneRecorder.release();
            microphoneRecorder = null;
            throw new IOException("Could not start microphone recording.", e);
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private void startGameAudioCapture() throws IOException {
        AudioPlaybackCaptureConfiguration captureConfiguration =
                new AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .build();
        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build();
        int bufferSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        if (bufferSize <= 0) throw new IOException("Could not configure game audio capture.");

        gameAudioRecord = new AudioRecord.Builder()
                .setAudioFormat(format)
                .setAudioPlaybackCaptureConfig(captureConfiguration)
                .setBufferSizeInBytes(bufferSize * 2)
                .build();
        if (gameAudioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
            gameAudioRecord.release();
            gameAudioRecord = null;
            throw new IOException("Could not initialize game audio capture.");
        }
        gameAudioRecord.startRecording();
        gameAudioThread = new Thread(this::captureGameAudio, "JG-Game-Audio");
        gameAudioThread.setDaemon(true);
    }

    private void captureGameAudio() {
        short[] buffer = new short[4096];
        try {
            while (audioCapturing) {
                int count = gameAudioRecord.read(buffer, 0, buffer.length);
                if (count > 0) gameAudioFile.write(buffer, count);
                else if (count < 0 && audioCapturing) throw new IOException("Game audio capture stopped unexpectedly.");
            }
        } catch (IOException | RuntimeException e) {
            if (audioCapturing) mainHandler.post(() -> failRecording(e));
        }
    }

    private void startVideoEncoding() throws IOException {
        List<String> command = new ArrayList<>();
        command.add(FFmpegPlugin.executablePath);
        command.add("-hide_banner");
        command.add("-loglevel");
        command.add("error");
        command.add("-y");
        command.add("-f");
        command.add("rawvideo");
        command.add("-pixel_format");
        command.add("rgba");
        command.add("-video_size");
        command.add(frameWidth + "x" + frameHeight);
        command.add("-framerate");
        command.add(String.valueOf(FRAME_RATE));
        command.add("-i");
        command.add("pipe:0");
        command.add("-vf");
        command.add("scale=-2:720");
        command.add("-an");
        command.add("-c:v");
        command.add("h264_mediacodec");
        command.add("-b:v");
        command.add("4500k");
        command.add("-pix_fmt");
        command.add("yuv420p");
        command.add("-movflags");
        command.add("+faststart");
        command.add(videoOnlyFile.getAbsolutePath());

        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        String oldPath = builder.environment().get("PATH");
        builder.environment().put("POJAV_FFMPEG_PATH", FFmpegPlugin.executablePath);
        builder.environment().put("PATH", FFmpegPlugin.libraryPath + File.pathSeparator
                + (oldPath == null ? "" : oldPath));
        try {
            videoProcess = builder.start();
        } catch (IOException e) {
            throw new IOException("Could not start the FFmpeg video encoder.", e);
        }
        videoInput = videoProcess.getOutputStream();
        processOutputThread = drainProcessOutput(videoProcess, "video");
    }

    private Thread drainProcessOutput(Process process, String name) {
        Thread thread = new Thread(() -> {
            try (InputStream input = process.getInputStream();
                 ByteArrayOutputStream lineBuffer = new ByteArrayOutputStream()) {
                int value;
                while ((value = input.read()) != -1) {
                    if (value == '\n') {
                        Log.w(TAG, name + " encoder: " + lineBuffer.toString("UTF-8"));
                        lineBuffer.reset();
                    } else {
                        lineBuffer.write(value);
                    }
                }
                if (lineBuffer.size() > 0) Log.w(TAG, name + " encoder: " + lineBuffer.toString("UTF-8"));
            } catch (IOException e) {
                Log.w(TAG, "Could not read " + name + " encoder output.", e);
            }
        }, "JG-FFmpeg-" + name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private void finishRecording() {
        Throwable failure = null;
        Uri published = null;
        try {
            stopAudioCapture();
            stopMicrophoneRecording();
            closeGameAudioFile();
            if (recordingFailure != null) {
                throw new IOException("Gameplay recording stopped after a capture error.", recordingFailure);
            }
            closeVideoInput();
            waitForProcess(videoProcess, "video encoder");
            if (processOutputThread != null) processOutputThread.join(3000);
            runMuxer();
            published = publishVideo(finalVideoFile);
        } catch (Throwable e) {
            failure = e;
            Log.e(TAG, "Gameplay recording failed.", e);
        } finally {
            stopAudioCapture();
            try {
                stopMicrophoneRecording();
            } catch (IOException e) {
                if (failure == null) failure = e;
                Log.w(TAG, "Could not finalize microphone capture.", e);
            }
            try {
                closeGameAudioFile();
            } catch (IOException e) {
                if (failure == null) failure = e;
                Log.w(TAG, "Could not finalize game audio capture.", e);
            }
            if (videoInput != null) {
                try {
                    closeVideoInput();
                } catch (IOException e) {
                    if (failure == null) failure = e;
                    Log.w(TAG, "Could not close the FFmpeg video input.", e);
                }
            }
            if (mediaProjection != null) {
                mediaProjection.stop();
                mediaProjection = null;
            }
            deleteTemporaryFiles();
            ExecutorService writer = frameWriter;
            frameWriter = null;
            if (writer != null) writer.shutdown();
            frameBitmap = null;
            pixels = null;
            rgba = null;
            stopping = false;
            if (failure != null) Log.w(TAG, "Temporary recording files were discarded.");
        }
        if (failure == null && published != null) {
            Uri completedVideo = published;
            mainHandler.post(() -> listener.onRecordingFinished(completedVideo));
        } else {
            Throwable reported = failure == null
                    ? new IOException("Gameplay recording did not produce a video file.") : failure;
            mainHandler.post(() -> listener.onRecordingError(reported));
        }
    }

    private void stopAudioCapture() {
        audioCapturing = false;
        if (gameAudioRecord != null) {
            try {
                if (gameAudioRecord.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    gameAudioRecord.stop();
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "Could not stop game audio capture cleanly.", e);
            }
        }
        if (gameAudioThread != null && gameAudioThread != Thread.currentThread()) {
            try {
                gameAudioThread.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                Log.w(TAG, "Interrupted while waiting for game audio capture to stop.", e);
            }
        }
        if (gameAudioRecord != null) {
            gameAudioRecord.release();
            gameAudioRecord = null;
        }
    }

    private void stopMicrophoneRecording() throws IOException {
        if (microphoneRecorder == null) return;
        try {
            microphoneRecorder.stop();
        } catch (RuntimeException e) {
            throw new IOException("The microphone recording was too short or could not be finalized.", e);
        } finally {
            microphoneRecorder.release();
            microphoneRecorder = null;
        }
    }

    private void closeGameAudioFile() throws IOException {
        if (gameAudioFile != null) {
            gameAudioFile.close();
            gameAudioFile = null;
        }
    }

    private void closeVideoInput() throws IOException {
        if (videoInput != null) {
            videoInput.close();
            videoInput = null;
        }
    }

    private void waitForProcess(Process process, String name) throws Exception {
        if (process == null) throw new IOException("FFmpeg " + name + " did not start.");
        if (!process.waitFor(45, TimeUnit.SECONDS)) {
            process.destroy();
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
            throw new IOException("FFmpeg " + name + " did not finish in time.");
        }
        if (process.exitValue() != 0) {
            throw new IOException("FFmpeg " + name + " exited with code " + process.exitValue() + ".");
        }
    }

    private void runMuxer() throws Exception {
        List<String> command = new ArrayList<>();
        command.add(FFmpegPlugin.executablePath);
        command.add("-hide_banner");
        command.add("-loglevel");
        command.add("error");
        command.add("-y");
        command.add("-i");
        command.add(videoOnlyFile.getAbsolutePath());
        command.add("-i");
        command.add(microphoneFile.getAbsolutePath());
        command.add("-i");
        command.add(gameAudioFilePath.getAbsolutePath());
        command.add("-filter_complex");
        command.add("[1:a][2:a]amix=inputs=2:duration=longest:dropout_transition=0[a]");
        command.add("-map");
        command.add("0:v:0");
        command.add("-map");
        command.add("[a]");
        command.add("-c:v");
        command.add("copy");
        command.add("-c:a");
        command.add("aac");
        command.add("-b:a");
        command.add("192k");
        command.add("-shortest");
        command.add("-movflags");
        command.add("+faststart");
        command.add(finalVideoFile.getAbsolutePath());

        Process muxer = createProcess(command, "mux");
        waitForProcess(muxer, "audio muxer");
    }

    private Process createProcess(List<String> command, String name) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        String oldPath = builder.environment().get("PATH");
        builder.environment().put("POJAV_FFMPEG_PATH", FFmpegPlugin.executablePath);
        builder.environment().put("PATH", FFmpegPlugin.libraryPath + File.pathSeparator
                + (oldPath == null ? "" : oldPath));
        Process process = builder.start();
        drainProcessOutput(process, name);
        try {
            if (!process.waitFor(1, TimeUnit.SECONDS) && !process.isAlive()) {
                throw new IOException("FFmpeg " + name + " stopped unexpectedly.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while starting FFmpeg " + name + ".", e);
        }
        if (!process.isAlive() && process.exitValue() != 0) {
            throw new IOException("FFmpeg " + name + " exited with code " + process.exitValue() + ".");
        }
        return process;
    }

    private Uri publishVideo(File videoFile) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, videoFile.getName());
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/JG Launcher");
        values.put(MediaStore.Video.Media.IS_PENDING, 1);
        Uri destination = context.getContentResolver().insert(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
        if (destination == null) throw new IOException("Could not create the video in Movies/JG Launcher.");

        try (InputStream input = new FileInputStream(videoFile);
             OutputStream output = context.getContentResolver().openOutputStream(destination, "w")) {
            if (output == null) throw new IOException("Could not open the saved video for writing.");
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.flush();
            values.clear();
            values.put(MediaStore.Video.Media.IS_PENDING, 0);
            if (context.getContentResolver().update(destination, values, null, null) != 1) {
                throw new IOException("Could not publish the saved gameplay video.");
            }
            return destination;
        } catch (IOException e) {
            context.getContentResolver().delete(destination, null, null);
            throw e;
        }
    }

    private void failRecording(Throwable error) {
        if (!recording) return;
        if (recordingFailure == null) recordingFailure = error;
        stopRecording();
    }

    private void cleanupAfterStartFailure() {
        recording = false;
        audioCapturing = false;
        if (gameAudioRecord != null) {
            try {
                gameAudioRecord.stop();
            } catch (RuntimeException ignored) {
            }
            gameAudioRecord.release();
            gameAudioRecord = null;
        }
        if (microphoneRecorder != null) {
            microphoneRecorder.release();
            microphoneRecorder = null;
        }
        if (videoInput != null) {
            try {
                videoInput.close();
            } catch (IOException ignored) {
            }
            videoInput = null;
        }
        if (videoProcess != null) {
            videoProcess.destroy();
            videoProcess = null;
        }
        if (gameAudioFile != null) {
            try {
                gameAudioFile.close();
            } catch (IOException ignored) {
            }
            gameAudioFile = null;
        }
        if (mediaProjection != null) {
            mediaProjection.unregisterCallback(projectionCallback);
            mediaProjection.stop();
            mediaProjection = null;
        }
        deleteTemporaryFiles();
    }

    private void deleteTemporaryFiles() {
        deleteFile(videoOnlyFile);
        deleteFile(microphoneFile);
        deleteFile(gameAudioFilePath);
        deleteFile(finalVideoFile);
        if (workDirectory != null) workDirectory.delete();
    }

    private static void deleteFile(File file) {
        if (file != null && file.exists() && !file.delete()) {
            Log.w(TAG, "Could not remove temporary file " + file.getName());
        }
    }

    private static final class PcmWavWriter {
        private final RandomAccessFile file;
        private final int sampleRate;
        private final int channels;
        private long dataLength;

        PcmWavWriter(File output, int sampleRate, int channels) throws IOException {
            this.file = new RandomAccessFile(output, "rw");
            this.file.setLength(0);
            this.file.write(new byte[44]);
            this.sampleRate = sampleRate;
            this.channels = channels;
        }

        synchronized void write(short[] samples, int count) throws IOException {
            byte[] bytes = new byte[count * 2];
            for (int i = 0, offset = 0; i < count; i++, offset += 2) {
                bytes[offset] = (byte) (samples[i] & 0xff);
                bytes[offset + 1] = (byte) ((samples[i] >> 8) & 0xff);
            }
            file.write(bytes);
            dataLength += bytes.length;
        }

        synchronized void close() throws IOException {
            file.seek(0);
            file.write(new byte[]{'R', 'I', 'F', 'F'});
            writeInt((int) (36 + dataLength));
            file.write(new byte[]{'W', 'A', 'V', 'E', 'f', 'm', 't', ' '});
            writeInt(16);
            writeShort(1);
            writeShort(channels);
            writeInt(sampleRate);
            writeInt(sampleRate * channels * 2);
            writeShort(channels * 2);
            writeShort(16);
            file.write(new byte[]{'d', 'a', 't', 'a'});
            writeInt((int) dataLength);
            file.getFD().sync();
            file.close();
        }

        private void writeShort(int value) throws IOException {
            file.write(value & 0xff);
            file.write((value >> 8) & 0xff);
        }

        private void writeInt(int value) throws IOException {
            file.write(value & 0xff);
            file.write((value >> 8) & 0xff);
            file.write((value >> 16) & 0xff);
            file.write((value >> 24) & 0xff);
        }
    }
}
