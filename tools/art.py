"""Render 'Satsuma', the original Luma Studio cutout still life.

Run with Python 3, NumPy and Pillow: python tools/art.py
No photographs, fonts, model weights or other input files are needed.
"""
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter

W, H = 1200, 1500
OUT = Path(__file__).resolve().parents[1] / 'app/src/main/assets/sample.jpg'
F = np.float32
PI = np.pi
sin, cos, exp, sqrt = np.sin, np.cos, np.exp, np.sqrt


def clamp(x):
    return np.clip(x, 0, 1)


def smooth(x):
    x = clamp(x)
    return x * x * (3 - 2 * x)


def bell(x):
    return exp(-x * x)


def rgb(r, g, b):
    return np.stack(np.broadcast_arrays(r, g, b), axis=-1).astype(F, copy=False)


def noise(shape, size):
    """Band-limited noise, with size in picture pixels."""
    h, w = shape
    plane = rng.standard_normal((max(2, round(h / size)), max(2, round(w / size))), dtype=F)
    if size == 1:
        return plane
    return np.array(Image.fromarray(plane).resize((w, h), Image.Resampling.BICUBIC))


def mix(a, b, t):
    return a + (b - a) * t[..., None]


def paste(image, color, alpha):
    image[:] = mix(image, color, clamp(alpha))


def surface(x, y, z):
    length = sqrt(x*x + y*y + z*z)
    return x / length, y / length, z / length


def sample(plane, x, y):
    i, j = x.astype(np.int32), y.astype(np.int32)
    a, b = x - i.astype(F), y - j.astype(F)
    top = plane[j, i] * (1-a) + plane[j, i+1] * a
    bot = plane[j+1, i] * (1-a) + plane[j+1, i+1] * a
    return top * (1-b) + bot * b


def background():
    y, x = np.indices((H, W), dtype=F)
    # Seamless apricot paper. The soft diagonal is the edge of a window.
    light = .41 + .39 * bell((x-265)/865) * bell((y-675)/955)
    light += .17 * np.tanh((y-.47*x+50)/117) - .11 * np.tanh((y-.47*x-1000)/96)
    light += .032 * noise(x.shape, 290) + .012 * noise(x.shape, 60)
    image = mix(rgb(228,188,151), rgb(255,242,215), light)
    # Penumbra, occlusion at the contact point and light scattered by the rind.
    def spot(cx, cy, width, height, slope=0):
        return bell((x-cx)/width) * bell((y-cy-slope*(x-cx))/height)
    paste(image, rgb(153,91,59), .27*spot(985,1186,535,144,-.051))
    paste(image, rgb(155,83,46), .42*spot(813,1217,414,82,-.046))
    paste(image, rgb(108,48,23), .57*spot(642,1228,226,35))
    paste(image, rgb(249,137,23), .31*spot(421,1209,206,95))
    return image


def glands():
    """Different-sized oil glands in a tangential height map of the peel."""
    side = 1248
    pores = np.zeros((side, side), F)
    for count, radius, depth in [(20000, 3, .64), (16500, 5, .85), (4300, 7, 1.08)]:
        i, j = rng.integers(radius, side-radius, (2, count))
        dx, dy = rng.uniform(-.5, .5, (2, count)).astype(F)
        strength = rng.uniform(.25, 1, count).astype(F) * depth
        for a in range(-radius, radius+1):
            for b in range(-radius, radius+1):
                d = ((a+dx)**2 + (b+dy)**2) / (radius*.39)**2
                # Tiny lip around each dimple, not a polka-dot albedo pattern.
                np.add.at(pores, (j+a, i+b), strength * ((1+.24)*exp(-d) - .24*exp(-.35*d)))
    return pores


def mandarin(canvas):
    image = canvas[430:1290, 105:1015]
    y, x = np.indices(image.shape[:2], dtype=F)
    x, y = x-455, y-424
    # Tilt an oblate spheroid, then displace the polar cap and segment seams.
    u, v = (.962*x-.273*y)/414, (-.273*x-.962*y)/378
    r = sqrt(u*u + v*v)
    phi = np.arctan2(v, u)
    profile = (1 + .012*sin(3*phi+.3) + .008*cos(5*phi-1.2) + .004*sin(9*phi)
               + .0028*noise(r.shape, 29) + .0011*noise(r.shape, 5))
    r /= profile
    z = sqrt(np.maximum(0, 1-r*r))
    p = .82*z - .572*v
    axis = .82*v + .572*z
    rho = sqrt(u*u + p*p)
    theta = np.arctan2(p, u) + .05 * noise(r.shape, 35)
    groove = np.power(.5+.5*cos(10*theta+.7*sin(3*theta)), 5)
    fold = np.power(.5+.5*cos(22*theta+1.8*sin(5*theta)), 7)
    cap = bell(rho/.155) * smooth(axis*2)
    d = (-20*cap - (5.3*groove + 2.2*fold) * bell(rho/.395) * smooth(axis*2)
         + 2.1*noise(r.shape, 92) + .74*noise(r.shape, 35) + .32*noise(r.shape, 11))
    # Equal-area projection compresses the pores towards the silhouette.
    scale = 410 * sqrt(2/(1+z)) / np.maximum(1, r)
    oil = sample(glands(), 624+u*scale, 624+v*scale)
    fleck = noise(r.shape, 2.6)
    rough = .099*noise(r.shape, 4.3) + .047*fleck + .023*noise(r.shape, 1)
    d += (rough - .98*oil) * (.7+.3*z)
    dy, dx = np.gradient(d)
    nx, ny, nz = surface(.962*u-.3*v-dx, -.273*u-1.054*v-dy, z)
    # A warm key, large overhead fill and cream-colored bounce card.
    lit = -.64*nx - .67*ny + .378*nz
    diffuse = np.maximum(lit, 0)
    wrap = smooth((lit+.57)/1.06)
    bounce = smooth((ny-.54)/.43) * (.65+.35*nx)
    warmth = (noise(r.shape, 105)*4.2 + noise(r.shape, 26)*2.8 + noise(r.shape, 7)*1.9
              + fleck*1.33 - oil*13 - 6*groove*cap)
    red = 171 + 72*wrap + 13*diffuse + 38*bounce + warmth*.55
    green = 53 + 55*wrap + 45*diffuse + 27*bounce + warmth
    blue = 9 + 7*wrap + 5*diffuse + 8*bounce + warmth*.22
    fruit = rgb(red, green, blue)
    # The specular lobe resolves into many tiny peel highlights.
    h = clamp(-.386*nx-.403*ny+.83*nz)
    sheen = .10*h**9 + .20*h**51 + .35*h**215
    sheen += .10 * (1-z)**3 * (.35+wrap) + .058*clamp(.87*nx-.21*ny+.44*nz)**16
    fruit = mix(fruit, rgb(255,252,233), sheen)
    fruit += rgb(4,19,8) * (wrap*(1-z)**2)[..., None]
    fruit *= (1 - .32*cap - .18*smooth((y-340)/42) * bell((x-25)/180))[..., None]
    # Leaf shade and the shadow of the short stem on the back shoulder.
    shade = bell((x-84)/147)*bell((y+327)/54) * .20
    shade += .23*bell((x+72-.87*(y+305))/24)*bell((y+305)/39)
    paste(fruit, rgb(109,50,8), shade)
    paste(image, fruit, smooth((1-r)*245+.5))


def stem(canvas):
    image = canvas[365:650, 354:600]
    y, x = np.indices(image.shape[:2], dtype=F)
    x, y = x+354, y+365
    # Five curled sepals, nestled in the central depression.
    u, v = (x-475)+.24*(y-557), 1.51*(y-557)-.27*(x-475)
    a = np.arctan2(v, u)
    r = sqrt(u*u + v*v)
    rays = (.5+.5*cos(5*a+.3+sin(3*a)+.39*sin(r/13)))**2.6
    tip = 23 + (34+7*cos(2*a))*rays + noise(x.shape, 5)*1.6
    paste(image, rgb(74,32,4), .64*smooth((tip-r+12)/15))
    value = .27+.34*rays + .15*sin(a-2.2) + .14*r/60 + .062*noise(x.shape, 3)
    sepals = mix(rgb(40,49,9), rgb(151,154,36), value)
    sepals += rgb(50,43,7) * bell((r-tip+2)/3)[..., None]
    paste(image, sepals, smooth((tip-r+1)/2))
    # Bent stalk under a small cut exposing warm, fibrous pith.
    t = (557-y)/142
    cx = 475 - 48*t + 5*sin(PI*t*1.5) + .55*noise(x.shape, 5)
    width = 9.6 + 9*bell(t/.08) + 3.5*bell((t-.67)/.09) + 1.3*cos(8*t)
    s = (x-cx)/width
    cut = y-415+.29*(x-422)
    grain = .06*noise(x.shape, 2)+.04*sin(22*s+3*sin(t*8))+.10*noise(x.shape, 9)
    woody = mix(rgb(50,47,13), rgb(183,169,77), .12+.7*bell((s+.55)/.62) + grain)
    woody = mix(woody, rgb(70,97,10), .56*clamp(1.2-t*1.4))
    paste(image, woody, smooth((1-abs(s))*5+.5)*smooth(cut+1)*smooth(558-y))
    end = sqrt(((x-422)/9.55)**2+(cut/4.4)**2)
    paste(image, rgb(190,144,77) + grain[..., None]*50, smooth((1-end)*4+.5))


def leaf(canvas):
    image = canvas[120:530, 420:1100]
    y, x = np.indices(image.shape[:2], dtype=F)
    x, y = x+420, y+120
    # Petiole sweeps up into the midrib, which rolls slightly at its tip.
    t = (x-444)/591
    s = clamp((t-.061)/.939)
    spine = 470-186*t - 78*sin(PI*t) + 7*sin(2*PI*t) - 25*s**9
    width = np.maximum(sin(PI*s), 0)**.79 * (124-26*s)
    width *= 1 + .035*sin(14*s+.8) + .018*cos(30*s) + .009*noise(x.shape, 11)
    width += 6*(1-s)**2
    skew = .18*cos(6*s-.55)-.07
    half = np.where(y < spine, -1., 1.).astype(F)
    width *= (1+skew*half)
    dist = y-spine
    u = dist/np.maximum(width, .1)
    edge = width-abs(dist) + .53*noise(x.shape, 3)
    inside = smooth(.5+edge*.75) * clamp(x-442) * clamp(1036-x)
    # Branch veins are oblique, curved, and staggered across the fold.
    a = clamp(abs(u))
    q = t - a*(.116 + .064*s) - .045*a*a + .008*sin(19*t+3*u)
    q = 10.7*q + .29*sin(q*11) + .14*half + .007*noise(x.shape, 7)
    branch = abs(q-np.rint(q))
    vein = bell(branch/.023) * (1-.85*a) * smooth(s*18)
    micro = (cos(55*q + 3*sin(a*16)) + sin(123*a + 4*sin(q*8))) * .012
    fluting = .043*cos(2*PI*q+.5) + .021*sin(4*PI*q)
    grain = noise(x.shape, 1.8)*.024 + noise(x.shape, 6)*.036 + noise(x.shape, 21)*.054
    green = .42 + .11*sin(7*t-.4) + .16*a - .11*half + .14*cos(10*t+u*2)
    green += fluting + grain + micro - .11*bell(u/.18) + .17*vein
    blade = mix(rgb(12,43,19), rgb(119,156,43), green)
    # Gloss of a curved, waxy surface. The far edge catches transmitted light.
    gleam = bell((t-.55+.15*u)/.21) * bell((u+.47)/.48)
    gleam += .31*bell((t-.24-.22*u)/.13) * bell((u-.45)/.38)
    blade = mix(blade, rgb(205,235,209), gleam*clamp(.36+grain+fluting*2.5))
    blade = mix(blade, rgb(215,220,75), .47*bell((edge-1)/2.2) * (.7-.3*half))
    blade = mix(blade, rgb(202,195,78), (.76+.1*grain)*bell((dist+1)/(6-5.2*s)))
    paste(image, blade, inside)


def render():
    global rng
    rng = np.random.default_rng(41709)
    image = background()
    mandarin(image)
    stem(image)
    leaf(image)
    # Slight lens softness and fine, predominantly luminance grain.
    shot = Image.fromarray(np.clip(image+.5, 0, 255).astype('uint8'))
    shot = np.array(shot.filter(ImageFilter.GaussianBlur(.58)), dtype=F)
    shot += noise((H,W), 1)[..., None]*1.58 + rng.standard_normal(shot.shape, dtype=F)*.61
    return Image.fromarray(np.clip(shot+.5, 0, 255).astype('uint8'))


if __name__ == '__main__':
    OUT.parent.mkdir(parents=True, exist_ok=True)
    render().save(OUT, quality=95, subsampling=0, optimize=True)
