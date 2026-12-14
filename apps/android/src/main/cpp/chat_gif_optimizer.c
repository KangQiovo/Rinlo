#include "chat_gif_optimizer.h"

#include "gif_lib.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

enum {
    max_input_bytes = 32 * 1024 * 1024,
    max_frame_pixels = 4 * 1024 * 1024,
    max_animation_pixels = 48 * 1024 * 1024,
    max_frames = 500,
};

typedef struct {
    FILE *stream;
    size_t remaining;
    bool failed;
    const uint8_t *input;
    uint8_t *output;
} BoundedFile;

typedef struct {
    int turns, width, height, left, top, right, bottom;
    bool mirrored;
    const float *matrix;
    GifByteType control[4];
} GifCrop;

static int read_bytes(GifFileType *gif, GifByteType *bytes, int length) {
    BoundedFile *const file = gif->UserData;
    if (length < 0 || (size_t)length > file->remaining) return 0;
    if (file->input) {
        memcpy(bytes, file->input, (size_t)length);
        file->input += length;
        file->remaining -= (size_t)length;
        return length;
    }
    const size_t read = fread(bytes, 1, (size_t)length, file->stream);
    file->remaining -= read;
    return (int)read;
}

static int write_bytes(GifFileType *gif, const GifByteType *bytes, int length) {
    BoundedFile *const file = gif->UserData;
    if (file->failed || length < 0 || (size_t)length > file->remaining) {
        file->failed = true;
        return 0;
    }
    if (file->output) {
        memcpy(file->output, bytes, (size_t)length);
        file->output += length;
        file->remaining -= (size_t)length;
        return length;
    }
    const size_t written = fwrite(bytes, 1, (size_t)length, file->stream);
    file->remaining -= written;
    file->failed = written != (size_t)length;
    return (int)written;
}

static FILE *open_duplicate(int descriptor, const char *mode) {
    const int duplicate = dup(descriptor);
    if (duplicate < 0) return NULL;
    FILE *const stream = fdopen(duplicate, mode);
    if (stream == NULL) close(duplicate);
    return stream;
}

static unsigned palette_size(unsigned largest_index) {
    unsigned size = 2;
    while (size <= largest_index) size *= 2;
    return size;
}

static ColorMapObject *trim_palette(const ColorMapObject *palette, unsigned largest_index) {
    ColorMapObject *const trimmed = GifMakeMapObject((int)palette_size(largest_index), palette->Colors);
    if (trimmed != NULL) trimmed->SortFlag = palette->SortFlag;
    return trimmed;
}

static bool copy_extension(GifFileType *source, GifFileType *output, int *transparent_index, bool *graphic_control,
                           GifCrop *crop) {
    int type;
    GifByteType *block;
    if (DGifGetExtension(source, &type, &block) != GIF_OK) return false;
    switch (type) {
        case GRAPHICS_EXT_FUNC_CODE:
            if (*graphic_control || block == NULL || block[0] != 4) return false;
            *graphic_control = true;
            *transparent_index = (block[1] & 1u) ? block[4] : -1;
            // Delay this block until we know if its entire frame lies outside the crop.
            if (crop) {
                memcpy(crop->control, block + 1, 4);
                output = NULL;
            }
            break;
        case APPLICATION_EXT_FUNC_CODE:
            // These loop blocks have no dependency on palette size. Other application data can.
            if (block == NULL || block[0] != 11 ||
                (memcmp(block + 1, "NETSCAPE2.0", 11) != 0 && memcmp(block + 1, "ANIMEXTS1.0", 11) != 0)) return false;
            break;
        case COMMENT_EXT_FUNC_CODE:
            break;
        default:
            // A plain text extension can draw with global indices outside any image descriptor.
            return false;
    }
    if (output != NULL && EGifPutExtensionLeader(output, type) != GIF_OK) return false;
    while (block != NULL) {
        if (output != NULL && EGifPutExtensionBlock(output, block[0], block + 1) != GIF_OK) return false;
        if (DGifGetExtensionNext(source, &block) != GIF_OK) return false;
        if (type == GRAPHICS_EXT_FUNC_CODE && block != NULL) return false;
    }
    return output == NULL || EGifPutExtensionTrailer(output) == GIF_OK;
}

static bool read_pixels(GifFileType *source, GifPixelType *raster, bool keep_raster,
                        int color_count, unsigned *largest_index) {
    const GifImageDesc *const image = &source->Image;
    for (int row = 0; row < image->Height; ++row) {
        GifPixelType *const line = raster + (keep_raster ? (size_t)row * (size_t)image->Width : 0);
        if (DGifGetLine(source, line, image->Width) != GIF_OK) return false;
        for (int column = 0; column < image->Width; ++column) {
            const GifPixelType index = line[column];
            if (index >= color_count) return false;
            if (index > *largest_index) *largest_index = index;
        }
    }
    return true;
}

static bool write_frame(GifFileType *output, const GifImageDesc *image,
                        GifPixelType *raster, unsigned largest_index) {
    ColorMapObject *trimmed = NULL;
    if (image->ColorMap != NULL) {
        trimmed = trim_palette(image->ColorMap, largest_index);
        if (trimmed == NULL) return false;
    }
    const int header = EGifPutImageDesc(output, image->Left, image->Top, image->Width,
                                        image->Height, image->Interlace, trimmed);
    if (trimmed != NULL) GifFreeMapObject(trimmed);
    if (header != GIF_OK) return false;
    // Reading and writing the same scanline order also retains GIF's interlaced order.
    for (int row = 0; row < image->Height; ++row) {
        if (EGifPutLine(output, raster + (size_t)row * (size_t)image->Width, image->Width) != GIF_OK) return false;
    }
    return true;
}

static GifByteType channel(const float *m, GifColorType color) {
    const float value = m[0] * color.Red + m[1] * color.Green + m[2] * color.Blue + m[4];
    return value <= 0 ? 0 : value >= 255 ? 255 : (GifByteType)(value + .5f);
}

// Palette transformations leave both the transparent index and the raster untouched.
static void tone(ColorMapObject *map, const float *matrix) {
    if (matrix && map) for (int i = 0; i < map->ColorCount; ++i) {
        const GifColorType color = map->Colors[i];
        map->Colors[i] = (GifColorType){channel(matrix, color), channel(matrix + 5, color),
                                        channel(matrix + 10, color)};
    }
}

// Operate on the visible rectangle of each delta frame. Never decode the whole animation at once.
static bool edit_frame(GifFileType *output, const GifImageDesc *image, GifPixelType *raster,
                       unsigned largest_index, const GifCrop *crop, bool has_control) {
    int x = image->Left, y = image->Top, w = image->Width, h = image->Height;
    // Rotate the frame bounds in the logical screen. The screen dimensions here are post-rotation.
    for (int turn = 0; turn < crop->turns; ++turn) {
        int next_width = ((crop->turns - turn) & 1) ? crop->width : crop->height;
        int prev_x = x, prev_w = w;
        x = next_width - y - h; y = prev_x; w = h; h = prev_w;
    }
    if (crop->mirrored) x = crop->width - x - w;
    const int left = x < crop->left ? crop->left : x;
    const int top = y < crop->top ? crop->top : y;
    const int right = x + w > crop->right ? crop->right : x + w;
    const int bottom = y + h > crop->bottom ? crop->bottom : y + h;
    GifImageDesc frame = *image;
    frame.Interlace = false;
    if (left >= right || top >= bottom) {
        // Retain the delay, including zero-delay frames, without touching any displayed pixels.
        GifByteType transparent[4] = {5, 0, 0, 0};
        if (has_control) memcpy(transparent + 1, crop->control + 1, 2);
        frame.Left = frame.Top = 0;
        frame.Width = frame.Height = 1;
        GifPixelType pixel = 0;
        return EGifPutExtension(output, GRAPHICS_EXT_FUNC_CODE, 4, transparent) == GIF_OK &&
               write_frame(output, &frame, &pixel, 0);
    }
    if (has_control && EGifPutExtension(output, GRAPHICS_EXT_FUNC_CODE, 4, crop->control) != GIF_OK) return false;
    frame.Left = left - crop->left;
    frame.Top = top - crop->top;
    frame.Width = right - left;
    frame.Height = bottom - top;
    tone(frame.ColorMap, crop->matrix);
    GifPixelType *selected = malloc((size_t)frame.Width * frame.Height);
    if (!selected) return false;
    // An interlaced GIF stores scanlines in four passes rather than display order.
    const int starts[] = {0, 4, 2, 1}, steps[] = {8, 8, 4, 2};
    int row = 0;
    for (int pass = 0; pass < (image->Interlace ? 4 : 1); ++pass) {
        for (int v = starts[pass]; v < image->Height; v += image->Interlace ? steps[pass] : 1, ++row) {
            for (int u = 0; u < image->Width; ++u) {
                int px = u, py = v;
                switch (crop->turns) {
                    case 1: px = w - v - 1; py = u; break;
                    case 2: px = w - u - 1; py = h - v - 1; break;
                    case 3: px = v; py = h - u - 1; break;
                }
                px = x + (crop->mirrored ? w - px - 1 : px);
                py += y;
                if (px >= left && px < right && py >= top && py < bottom)
                    selected[(py - top) * frame.Width + px - left] = raster[row * image->Width + u];
            }
        }
    }
    const bool okay = write_frame(output, &frame, selected, largest_index);
    free(selected);
    return okay;
}

static bool process_records(GifFileType *source, GifFileType *output, unsigned *global_largest_index, GifCrop *crop) {
    GifPixelType *raster = NULL;
    size_t raster_capacity = 0, animation_pixels = 0;
    unsigned frames = 0;
    int transparent_index = -1;
    bool graphic_control = false;
    bool complete = false;
    GifRecordType record;
    while (DGifGetRecordType(source, &record) == GIF_OK) {
        if (record == TERMINATE_RECORD_TYPE) {
            complete = frames > 0 && !graphic_control;
            break;
        }
        if (record == EXTENSION_RECORD_TYPE) {
            if (!copy_extension(source, output, &transparent_index, &graphic_control, crop)) break;
            continue;
        }
        if (record != IMAGE_DESC_RECORD_TYPE || ++frames > max_frames || DGifGetImageHeader(source) != GIF_OK) break;
        const GifImageDesc *const image = &source->Image;
        if (image->Width <= 0 || image->Height <= 0 || image->Left + image->Width > source->SWidth ||
            image->Top + image->Height > source->SHeight) break;
        const size_t pixels = (size_t)image->Width * (size_t)image->Height;
        if (pixels > max_frame_pixels || pixels > max_animation_pixels - animation_pixels) break;
        animation_pixels += pixels;

        const ColorMapObject *const palette = image->ColorMap != NULL ? image->ColorMap : source->SColorMap;
        if (palette == NULL || transparent_index >= palette->ColorCount) break;
        const size_t needed = output != NULL ? pixels : (size_t)image->Width;
        if (needed > raster_capacity) {
            GifPixelType *const buffer = realloc(raster, needed);
            if (buffer == NULL) break;
            raster = buffer;
            raster_capacity = needed;
        }
        unsigned largest_index = transparent_index < 0 ? 0 : (unsigned)transparent_index;
        if (!read_pixels(source, raster, output != NULL, palette->ColorCount, &largest_index)) break;
        if (image->ColorMap == NULL) {
            if (output != NULL && largest_index > *global_largest_index) break;
            if (largest_index > *global_largest_index) *global_largest_index = largest_index;
        }
        if (crop) {
            if (!edit_frame(output, image, raster, largest_index, crop, graphic_control)) break;
        } else if (output != NULL && !write_frame(output, image, raster, largest_index)) break;
        transparent_index = -1;
        graphic_control = false;
    }
    free(raster);
    return complete;
}

static bool scan_gif(BoundedFile *input, GifFileType *output, unsigned *global_largest_index) {
    GifFileType *const source = DGifOpen(input, read_bytes, NULL);
    if (source == NULL) return false;
    bool okay = source->SWidth > 0 && source->SHeight > 0 &&
        (size_t)source->SWidth * (size_t)source->SHeight <= max_frame_pixels;
    if (okay && source->SColorMap != NULL) {
        okay = source->SBackGroundColor >= 0 && source->SBackGroundColor < source->SColorMap->ColorCount;
        if (okay && output == NULL) *global_largest_index = (unsigned)source->SBackGroundColor;
    }
    if (okay && output != NULL) {
        ColorMapObject *trimmed = NULL;
        if (source->SColorMap != NULL && *global_largest_index < (unsigned)source->SColorMap->ColorCount) {
            trimmed = trim_palette(source->SColorMap, *global_largest_index);
        }
        output->AspectByte = source->AspectByte;
        EGifSetGifVersion(output, true);
        okay = (source->SColorMap == NULL || trimmed != NULL) &&
            EGifPutScreenDesc(output, source->SWidth, source->SHeight, source->SColorResolution,
                              source->SBackGroundColor, trimmed) == GIF_OK;
        if (trimmed != NULL) GifFreeMapObject(trimmed);
    }
    okay = okay && process_records(source, output, global_largest_index, NULL) && input->remaining == 0;
    return DGifCloseFile(source, NULL) == GIF_OK && okay;
}

bool rinlo_gif_optimize(int input_fd, int output_fd, uint64_t max_output_bytes) {
    struct stat input_stat, output_stat;
    if (max_output_bytes == 0 || fstat(input_fd, &input_stat) != 0 || fstat(output_fd, &output_stat) != 0 ||
        !S_ISREG(input_stat.st_mode) || !S_ISREG(output_stat.st_mode) ||
        input_stat.st_size < 14 || input_stat.st_size > max_input_bytes ||
        (input_stat.st_dev == output_stat.st_dev && input_stat.st_ino == output_stat.st_ino)) return false;

    const size_t input_size = (size_t)input_stat.st_size;
    const size_t output_budget = max_output_bytes < input_size ? (size_t)max_output_bytes : input_size - 1;
    FILE *const source = open_duplicate(input_fd, "rb");
    if (source == NULL) return false;
    unsigned global_largest_index = 0;
    BoundedFile input = {.stream = source, .remaining = input_size};
    bool saved = false;
    if (fseeko(source, 0, SEEK_SET) == 0 && scan_gif(&input, NULL, &global_largest_index) &&
        fseeko(source, 0, SEEK_SET) == 0 && ftruncate(output_fd, 0) == 0 && lseek(output_fd, 0, SEEK_SET) == 0) {
        FILE *const destination = open_duplicate(output_fd, "wb");
        if (destination != NULL) {
            input.remaining = input_size;
            BoundedFile output = {.stream = destination, .remaining = output_budget};
            GifFileType *const gif = EGifOpen(&output, write_bytes, NULL);
            if (gif != NULL) {
                const bool scanned = scan_gif(&input, gif, &global_largest_index);
                saved = EGifCloseFile(gif, NULL) == GIF_OK && scanned && !output.failed;
            }
            if (fclose(destination) != 0) saved = false;
        }
    }
    fclose(source);
    if (!saved) ftruncate(output_fd, 0);
    return saved;
}

size_t rinlo_gif_edit(const uint8_t *source, size_t length, uint8_t *output, size_t capacity,
                      const float bounds[4], int turns, bool mirrored, const float *color_matrix) {
    if (!source || !output || !bounds || length > max_input_bytes || capacity > max_input_bytes ||
        length < 14 || capacity < 14 || turns < 0 || turns > 3 ||
        !(bounds[0] >= 0 && bounds[1] >= 0 && bounds[0] < bounds[2] && bounds[1] < bounds[3] &&
          bounds[2] <= 1 && bounds[3] <= 1)) return 0;
    if (color_matrix) for (int i = 0; i < 20; ++i)
        if (!(color_matrix[i] >= -1024 && color_matrix[i] <= 1024)) return 0;
    BoundedFile in = {.remaining = length, .input = source};
    BoundedFile out = {.remaining = capacity, .output = output};
    GifFileType *gif = DGifOpen(&in, read_bytes, NULL);
    if (!gif) return 0;
    bool okay = gif->SWidth > 0 && gif->SHeight > 0 && (size_t)gif->SWidth * gif->SHeight <= max_frame_pixels &&
        (!gif->SColorMap || (gif->SBackGroundColor >= 0 && gif->SBackGroundColor < gif->SColorMap->ColorCount));
    GifFileType *target = okay ? EGifOpen(&out, write_bytes, NULL) : NULL;
    if (target) {
        const int w = turns % 2 ? gif->SHeight : gif->SWidth, h = turns % 2 ? gif->SWidth : gif->SHeight;
        GifCrop crop = {.turns = turns, .width = w, .height = h, .mirrored = mirrored, .matrix = color_matrix,
            .left = (int)(bounds[0] * w + .5f), .top = (int)(bounds[1] * h + .5f),
            .right = (int)(bounds[2] * w + .5f), .bottom = (int)(bounds[3] * h + .5f)};
        if (crop.left == w) --crop.left;
        if (crop.top == h) --crop.top;
        if (crop.right <= crop.left) crop.right = crop.left + 1;
        if (crop.bottom <= crop.top) crop.bottom = crop.top + 1;
        unsigned largest = gif->SColorMap ? (unsigned)gif->SColorMap->ColorCount - 1 : 0;
        tone(gif->SColorMap, color_matrix);
        EGifSetGifVersion(target, true);
        okay = EGifPutScreenDesc(target, crop.right - crop.left, crop.bottom - crop.top, gif->SColorResolution,
                                  gif->SBackGroundColor, gif->SColorMap) == GIF_OK &&
            process_records(gif, target, &largest, &crop) && in.remaining == 0;
        okay = EGifCloseFile(target, NULL) == GIF_OK && okay;
    } else okay = false;
    return DGifCloseFile(gif, NULL) == GIF_OK && okay && !out.failed ? capacity - out.remaining : 0;
}
