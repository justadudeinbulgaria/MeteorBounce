#!/usr/bin/env python3
"""
Renders a 5-minute 1920x1080 60fps H.264 + AAC showcase clip of MeteorBounce's
live GLSL cosmic purple shader (background.frag) paired with its original
dark-cosmic PS4-inspired menu soundtrack (menu_cosmos.ogg).

Uses a tiny headless macOS OpenGL 4.1 Core (CGL) FBO renderer on the Apple GPU
streaming raw frames directly into ffmpeg (zero multi-GB temp files).
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
import tempfile
import time
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
SHADER_PATH = (
    REPO_ROOT / "LiquidBounce/src-theme/public/backgrounds/background.frag"
)
MUSIC_PATH = (
    REPO_ROOT / "LiquidBounce/src/main/resources/resources/liquidbounce/sounds/menu_cosmos.ogg"
)
LOGO_PATH = (
    REPO_ROOT / "LiquidBounce/src/main/resources/resources/liquidbounce/logo_banner.png"
)
DEFAULT_OUT = REPO_ROOT / "MeteorBounce_Cosmic_Menu_Preview_5min.mp4"

C_RENDERER_SRC = r"""
#define GL_SILENCE_DEPRECATION
#include <OpenGL/OpenGL.h>
#include <OpenGL/gl3.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static char *read_file(const char *path) {
    FILE *f = fopen(path, "rb");
    if (!f) { perror("fopen"); return NULL; }
    fseek(f, 0, SEEK_END);
    long len = ftell(f);
    fseek(f, 0, SEEK_SET);
    char *buf = (char *)malloc((size_t)len + 1);
    if (!buf) { fclose(f); return NULL; }
    if (fread(buf, 1, (size_t)len, f) != (size_t)len) { free(buf); fclose(f); return NULL; }
    buf[len] = '\0';
    fclose(f);
    return buf;
}

static GLuint compile_shader(GLenum type, const char *src) {
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, NULL);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[4096];
        glGetShaderInfoLog(s, sizeof(log), NULL, log);
        fprintf(stderr, "Shader compile error:\n%s\n", log);
        return 0;
    }
    return s;
}

int main(int argc, char **argv) {
    if (argc < 5) {
        fprintf(stderr, "Usage: %s <frag_path> <width> <height> <fps> <duration_s>\n", argv[0]);
        return 2;
    }
    const char *frag_path = argv[1];
    int W = atoi(argv[2]);
    int H = atoi(argv[3]);
    int fps = atoi(argv[4]);
    double duration = atof(argv[5]);
    long total_frames = (long)llround(duration * (double)fps);

    CGLPixelFormatAttribute attrs[] = {
        kCGLPFAOpenGLProfile, (CGLPixelFormatAttribute)kCGLOGLPVersion_3_2_Core,
        kCGLPFAColorSize, (CGLPixelFormatAttribute)24,
        kCGLPFAAlphaSize, (CGLPixelFormatAttribute)8,
        kCGLPFAAccelerated,
        (CGLPixelFormatAttribute)0
    };
    CGLPixelFormatObj pix = NULL;
    GLint npix = 0;
    CGLError err = CGLChoosePixelFormat(attrs, &pix, &npix);
    if (err != kCGLNoError || !pix) {
        fprintf(stderr, "CGLChoosePixelFormat failed: %d\n", err);
        return 1;
    }
    CGLContextObj ctx = NULL;
    err = CGLCreateContext(pix, NULL, &ctx);
    CGLDestroyPixelFormat(pix);
    if (err != kCGLNoError || !ctx) {
        fprintf(stderr, "CGLCreateContext failed: %d\n", err);
        return 1;
    }
    CGLSetCurrentContext(ctx);

    const char *vert_src =
        "#version 330 core\n"
        "const vec2 POS[3] = vec2[3](vec2(-1.0, -1.0), vec2(3.0, -1.0), vec2(-1.0, 3.0));\n"
        "void main() { gl_Position = vec4(POS[gl_VertexID], 0.0, 1.0); }\n";

    char *frag_src = read_file(frag_path);
    if (!frag_src) return 1;

    GLuint vs = compile_shader(GL_VERTEX_SHADER, vert_src);
    GLuint fs = compile_shader(GL_FRAGMENT_SHADER, frag_src);
    free(frag_src);
    if (!vs || !fs) return 1;

    GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glLinkProgram(prog);
    GLint linked = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &linked);
    if (!linked) {
        char log[4096];
        glGetProgramInfoLog(prog, sizeof(log), NULL, log);
        fprintf(stderr, "Program link error:\n%s\n", log);
        return 1;
    }
    glDeleteShader(vs);
    glDeleteShader(fs);

    GLuint vao = 0;
    glGenVertexArrays(1, &vao);
    glBindVertexArray(vao);

    // Offscreen FBO + RGBA8 texture
    GLuint fbo = 0, tex = 0;
    glGenFramebuffers(1, &fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_2D, tex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, W, H, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
        fprintf(stderr, "Framebuffer incomplete\n");
        return 1;
    }

    // Bind ThemeBackgroundData UBO (std140: float time @0, vec2 mouse @8, vec2 resolution @16)
    GLuint block_idx = glGetUniformBlockIndex(prog, "ThemeBackgroundData");
    if (block_idx == GL_INVALID_INDEX) {
        fprintf(stderr, "ThemeBackgroundData UBO not found\n");
        return 1;
    }
    glUniformBlockBinding(prog, block_idx, 0);
    GLuint ubo = 0;
    glGenBuffers(1, &ubo);
    glBindBufferBase(GL_UNIFORM_BUFFER, 0, ubo);
    float ubo_data[8] = {0};
    glBufferData(GL_UNIFORM_BUFFER, sizeof(ubo_data), ubo_data, GL_DYNAMIC_DRAW);

    // Double-buffered PBOs for fast async GPU -> CPU readback
    size_t frame_bytes = (size_t)W * (size_t)H * 3;
    unsigned char *row_buf = (unsigned char *)malloc(frame_bytes);
    if (!row_buf) return 1;

    glViewport(0, 0, W, H);
    glUseProgram(prog);
    glPixelStorei(GL_PACK_ALIGNMENT, 1);

    for (long f = 0; f < total_frames; f++) {
        double t = (double)f / (double)fps;
        // Gentle hypnotic mouse parallax orbit across the cosmic sky
        float mx = (float)(W * (0.5 + 0.24 * sin(t * 0.11)));
        float my = (float)(H * (0.5 + 0.16 * cos(t * 0.085)));
        ubo_data[0] = (float)t;
        ubo_data[1] = 0.0f;
        ubo_data[2] = mx;
        ubo_data[3] = my;
        ubo_data[4] = (float)W;
        ubo_data[5] = (float)H;
        glBufferSubData(GL_UNIFORM_BUFFER, 0, sizeof(ubo_data), ubo_data);

        glDrawArrays(GL_TRIANGLES, 0, 3);
        glReadPixels(0, 0, W, H, GL_RGB, GL_UNSIGNED_BYTE, row_buf);

        if (fwrite(row_buf, 1, frame_bytes, stdout) != frame_bytes) {
            break;
        }
        if ((f + 1) % (fps * 30) == 0 || f + 1 == total_frames) {
            fprintf(stderr, "Rendered %ld / %ld frames (%.1f%%)\n",
                    f + 1, total_frames, 100.0 * (double)(f + 1) / (double)total_frames);
        }
    }

    free(row_buf);
    CGLSetCurrentContext(NULL);
    CGLDestroyContext(ctx);
    return 0;
}
"""


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--duration", type=float, default=300.0, help="Duration in seconds (default 300 = 5m)")
    parser.add_argument("--width", type=int, default=1920)
    parser.add_argument("--height", type=int, default=1080)
    parser.add_argument("--fps", type=int, default=60)
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT)
    args = parser.parse_args()

    t0 = time.monotonic()
    with tempfile.TemporaryDirectory() as tmpdir:
        c_file = Path(tmpdir) / "render_shader.c"
        bin_file = Path(tmpdir) / "render_shader"
        c_file.write_text(C_RENDERER_SRC, encoding="utf-8")

        print("Compiling headless Apple GPU OpenGL 4.1 shader renderer...")
        subprocess.run(
            ["clang", "-O3", str(c_file), "-o", str(bin_file), "-framework", "OpenGL", "-lm"],
            check=True,
        )

        fade_in_v = 2.0
        fade_out_v = 3.5
        fade_out_v_start = max(0.0, args.duration - fade_out_v)
        fade_in_a = 1.8
        fade_out_a = 4.5
        fade_out_a_start = max(0.0, args.duration - fade_out_a)

        # Flip OpenGL bottom-up scanlines, apply ultra-subtle 1-level dither to prevent
        # 8-bit yuv420p gradient banding in dark purple skies, overlay crisp MeteorBounce
        # logo watermark cleanly in bottom-left, and apply smooth cinematic fade-in/out.
        logo_w = max(180, int(args.width * 0.165))
        margin_x = int(args.width * 0.026)
        margin_y = int(args.height * 0.036)
        filter_complex = (
            f"[0:v]vflip,noise=alls=1:allf=t+u[bg];"
            f"[1:v]scale={logo_w}:-1:flags=lanczos,format=rgba,colorchannelmixer=aa=0.82[logo];"
            f"[bg][logo]overlay={margin_x}:H-h-{margin_y}:format=auto,"
            f"fade=t=in:st=0:d={fade_in_v},"
            f"fade=t=out:st={fade_out_v_start:.3f}:d={fade_out_v}[vout];"
            f"[2:a]atrim=0:{args.duration:.3f},asetpts=PTS-STARTPTS,"
            f"afade=t=in:st=0:d={fade_in_a},"
            f"afade=t=out:st={fade_out_a_start:.3f}:d={fade_out_a}[aout]"
        )

        audio_input_args: list[str]
        if MUSIC_PATH.is_file():
            audio_input_args = ["-stream_loop", "-1", "-i", str(MUSIC_PATH)]
        else:
            import soundfile as sf
            sys.path.insert(0, str(Path(__file__).resolve().parent))
            from cosmic_ambient_proto import CosmicAmbientSynth, SR

            synth_wav = Path(tmpdir) / "cosmic_generative.wav"
            print(f"Synthesizing {args.duration:.0f}s of infinite generative cosmic ambient audio...")
            synth = CosmicAmbientSynth()
            total_samples = int(args.duration * SR) + SR
            with sf.SoundFile(str(synth_wav), "w", samplerate=SR, channels=2, subtype="PCM_16") as wf:
                done = 0
                while done < total_samples:
                    n = min(16_384, total_samples - done)
                    wf.write(synth.next_chunk_pcm16(n))
                    done += n
            audio_input_args = ["-i", str(synth_wav)]

        ffmpeg_cmd = [
            "ffmpeg",
            "-y",
            "-v",
            "warning",
            "-f",
            "rawvideo",
            "-pix_fmt",
            "rgb24",
            "-s",
            f"{args.width}x{args.height}",
            "-r",
            str(args.fps),
            "-i",
            "pipe:0",
            "-i",
            str(LOGO_PATH),
            *audio_input_args,
            "-filter_complex",
            filter_complex,
            "-map",
            "[vout]",
            "-map",
            "[aout]",
            "-c:v",
            "libx264",
            "-preset",
            "fast",
            "-crf",
            "20",
            "-pix_fmt",
            "yuv420p",
            "-color_primaries",
            "bt709",
            "-color_trc",
            "bt709",
            "-colorspace",
            "bt709",
            "-c:a",
            "aac_at",
            "-b:a",
            "256k",
            "-ar",
            "48000",
            "-ac",
            "2",
            "-movflags",
            "+faststart",
            "-t",
            f"{args.duration:.3f}",
            str(args.out),
        ]

        print(f"Rendering {args.duration:.0f}s @ {args.width}x{args.height} {args.fps}fps -> {args.out}")
        renderer = subprocess.Popen(
            [str(bin_file), str(SHADER_PATH), str(args.width), str(args.height), str(args.fps), str(args.duration)],
            stdout=subprocess.PIPE,
            stderr=sys.stderr,
        )
        encoder = subprocess.Popen(ffmpeg_cmd, stdin=renderer.stdout, stderr=sys.stderr)
        assert renderer.stdout is not None
        renderer.stdout.close()

        enc_rc = encoder.wait()
        ren_rc = renderer.wait()
        if ren_rc != 0 or enc_rc != 0:
            raise RuntimeError(f"Render failed (renderer={ren_rc}, ffmpeg={enc_rc})")

    elapsed = time.monotonic() - t0
    size_mb = args.out.stat().st_size / (1024.0 * 1024.0)
    print(f"Done in {elapsed:.1f}s -> {args.out} ({size_mb:.1f} MB)")


if __name__ == "__main__":
    main()
