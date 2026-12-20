// Convert decoded NanoUniverse quadrants into ETC2 KTX1 cubemaps for Filament.
#include <Etc.h>
#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <vector>

using namespace std;
namespace fs = std::filesystem;

static void pack(const fs::path& input, const fs::path& output, char layer, int tile) {
    const int width = tile * 2;
    uint32_t levels = 0;
    for (int n = width; n; n >>= 1) ++levels;
    ofstream file(output, ios::binary);
    file.exceptions(ios::failbit | ios::badbit);
    // Little-endian KTX1, compressed GL_COMPRESSED_RGB8_ETC2, six faces.
    const uint32_t header[] = {0x58544bab, 0xbb313120, 0x0a1a0a0d, 0x04030201,
        0, 1, 0, 0x9274, 0x1907, uint32_t(width), uint32_t(width), 0, 0, 6, levels, 0};
    file.write(reinterpret_cast<const char*>(header), sizeof(header));

    // Apple groups tiles by -X, +X, +Z, -Z, +Y, -Y. Within each group
    // the quadrants are top left, top right, bottom left, bottom right.
    const int firstTile[] = {4, 0, 16, 20, 8, 12};
    vector<uint8_t> pixels(tile * tile * 4);
    vector<float> face(width * width * 4);
    for (int f = 0; f < 6; ++f) {
        for (int q = 0; q < 4; ++q) {
            char name[48];
            snprintf(name, sizeof(name), "p03-i%02d-%c.rgba", firstTile[f] + q, layer);
            ifstream src(input / name, ios::binary);
            src.exceptions(ios::failbit | ios::badbit);
            src.read(reinterpret_cast<char*>(pixels.data()), pixels.size());
            for (int y = 0; y < tile; ++y) {
                for (int x = 0; x < tile; ++x) {
                    const int dst = ((y + (q / 2) * tile) * width + x + (q % 2) * tile) * 4;
                    for (int k = 0; k < 3; ++k)
                        face[dst+k] = pixels[(y * tile + x) * 4 + k] / 255.f;
                    face[dst+3] = 1.f;
                }
            }
        }
        streamoff offset = sizeof(header);
        for (int n = width; n; n >>= 1) {
            unsigned char* bits = nullptr;
            unsigned int bytes, w, h;
            int ms;
            Etc::Encode(face.data(), n, n, Etc::Image::Format::RGB8, Etc::RGBX,
                        0.f, 4, 4, &bits, &bytes, &w, &h, &ms);
            if (!bits || bytes != 8 * ((n+3)/4) * ((n+3)/4)) throw runtime_error("ETC2 size");
            file.seekp(offset);
            file.write(reinterpret_cast<const char*>(&bytes), 4);
            file.seekp(offset + 4 + f * bytes);
            file.write(reinterpret_cast<const char*>(bits), bytes);
            delete[] bits;
            offset += 4 + 6 * bytes;
            const int next = n / 2;
            for (int y = 0; y < next; ++y) {
                for (int x = 0; x < next; ++x) {
                    for (int k = 0; k < 4; ++k) {
                        int p = (2*y*n + 2*x) * 4 + k;
                        face[(y*next+x)*4+k] = (face[p] + face[p+4] +
                            face[p+4*n] + face[p+4*n+4]) * 0.25f;
                    }
                }
            }
        }
    }
}

int main(int argc, char** argv) {
    if (argc != 3) return 1;
    fs::path dir(argv[2]);
    fs::create_directories(dir);
    pack(argv[1], dir / "day.ktx", 'a', 1024);
    pack(argv[1], dir / "night.ktx", 'e', 992);
    pack(argv[1], dir / "clouds.ktx", 'c', 512);
}
