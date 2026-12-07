// Generates a simple 1024x1024 brand PNG for `tauri icon`.
// Solid dark-blue background with a light-blue "E" square pattern - no deps.
import { deflateSync } from 'node:zlib'
import { writeFileSync } from 'node:fs'

const W = 1024
const H = 1024

function crc32(buf) {
  let table = crc32.table
  if (!table) {
    table = crc32.table = new Int32Array(256)
    for (let n = 0; n < 256; n++) {
      let c = n
      for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
      table[n] = c
    }
  }
  let crc = -1
  for (let i = 0; i < buf.length; i++) crc = (crc >>> 8) ^ table[(crc ^ buf[i]) & 0xff]
  return (crc ^ -1) >>> 0
}

function chunk(type, data) {
  const len = Buffer.alloc(4)
  len.writeUInt32BE(data.length)
  const body = Buffer.concat([Buffer.from(type, 'ascii'), data])
  const crc = Buffer.alloc(4)
  crc.writeUInt32BE(crc32(body))
  return Buffer.concat([len, body, crc])
}

function pixel(x, y) {
  // dark navy background, rounded light-blue rounded square, white "E" bars
  const bg = [31, 45, 61]
  const card = [64, 158, 255]
  const white = [255, 255, 255]
  const m = 140 // card margin
  const r = 120 // corner radius
  const inCard =
    x >= m && x < W - m && y >= m && y < H - m &&
    (Math.min(x - m, W - m - 1 - x, y - m, H - m - 1 - y) < r - Math.floor(r * 0.28) || true)
  // simple rounded rect check
  const cx = Math.max(m + r - x, x - (W - m - r), 0)
  const cy = Math.max(m + r - y, y - (H - m - r), 0)
  const roundedIn = x >= m && x < W - m && y >= m && y < H - m && cx * cx + cy * cy <= r * r
  if (roundedIn) {
    // draw "E": three white bars on the left half
    const bx0 = 330, bx1 = 700
    const bars = [
      [330, 340, 700, 440],
      [330, 460, 620, 560],
      [330, 580, 700, 680],
    ]
    for (const [x0, y0, x1, y1] of bars) {
      if (x >= x0 && x < x1 && y >= y0 && y < y1) return white
    }
    void bx0; void bx1
    return card
  }
  void inCard
  return bg
}

const rows = []
for (let y = 0; y < H; y++) {
  const row = Buffer.alloc(1 + W * 3)
  for (let x = 0; x < W; x++) {
    const [r, g, b] = pixel(x, y)
    row.writeUInt8(r, 1 + x * 3)
    row.writeUInt8(g, 2 + x * 3)
    row.writeUInt8(b, 3 + x * 3)
  }
  rows.push(row)
}

const ihdr = Buffer.alloc(13)
ihdr.writeUInt32BE(W, 0)
ihdr.writeUInt32BE(H, 4)
ihdr.writeUInt8(8, 8) // bit depth
ihdr.writeUInt8(2, 9) // color type RGB
const png = Buffer.concat([
  Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
  chunk('IHDR', ihdr),
  chunk('IDAT', deflateSync(Buffer.concat(rows))),
  chunk('IEND', Buffer.alloc(0)),
])

writeFileSync(new URL('./appicon.png', import.meta.url), png)
console.log('appicon.png written:', png.length, 'bytes')
