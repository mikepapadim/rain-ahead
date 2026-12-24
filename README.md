# Rain Ahead

Pick a storm, or the radar of right now. A neural network imagines eight possible next hours, out of noise. Click on a town, and see how many of them bring rain.

It is all Java, in one process. A [TornadoVM](https://github.com/beehive-lab/TornadoVM) kernel sees where the rain is going, a network in [jitNN](https://github.com/beestream-ai/jitNN) imagines what motion alone gets wrong, and a [Quarkus](https://quarkus.io) server puts it on a page. The network was trained in Java too.

![A storm over Alabama, in 3D; eight futures form out of noise, then the chance of rain and what really came](media/rain-ahead.gif)

[The same as a video](media/rain-ahead.mp4). For the recording, the radar of right now was downloaded beforehand; that takes a few seconds.

## Run it

With [JBang](https://www.jbang.dev), without cloning anything:

```bash
jbang rain@mikepapadim/rain-ahead
```

Or from a clone:

```bash
git clone https://github.com/mikepapadim/rain-ahead && cd rain-ahead
jbang rain
```

Then open http://localhost:8099. The network, 14 MB, and three storms are part of the program. TornadoVM comes from Maven Central; there is no SDK to install.

You need Linux x86-64, an NVIDIA GPU and its driver, and the CUDA toolkit 12.6 or newer. JBang fetches JDK 25 if you do not have it.

**Mac:** the Metal driver for Apple silicon is included, but nobody has run this demo on a Mac yet. [MAC_TESTING.md](MAC_TESTING.md) lists what is left to test.

`PORT` changes the port. The server listens on localhost only. **Right now** downloads four pictures from NOAA's public archive, about 5 MB; nothing else leaves or enters your computer.

### Start faster with Leyden

```bash
./run.sh
```

The first run builds the demo and records an [AOT cache](https://openjdk.org/jeps/514). Later runs start from that cache. It needs JDK 25 on the `PATH` or in `JAVA_HOME`. `./run.sh --plain` starts without the cache.

| Median of 5 starts, RTX 4090, JDK 25.0.2 | Without | With |
|---|---:|---:|
| The page answers | 0.55 s | 0.26 s |
| The network is on the GPU | 2.69 s | 2.09 s |

The kernels are still compiled for the GPU at each start; the cache does not cover them.

## Try

1. **Press Imagine again** and watch the futures form out of noise. They agree on the big storm and differ in the small ones. That is the point.
2. **Click on a town** in the frame. The columns count, for each ten minutes, how many of the eight futures have rain there.
3. **Press Chance of rain**, then **What really came**. The storms on the page are from days that the network was not trained on.
4. **Press Right now.** This is the radar of the United States, a few minutes old. Nobody knows yet whether the network is right.
5. **Click anywhere else on the map** to move the frame there. Drag to look from the side.
6. **Show the code.**

## How it works

```
radar ─> kernel (TornadoVM): where does the rain go? ─> the rain, carried on ─┐
      └──────────────────────────── the last half hour ──────────────────────┼─> network (jitNN), 16 steps ─> eight possible hours
                                                                       noise ┘
```

1. **The radar** is NOAA's [MRMS](https://www.nssl.noaa.gov/projects/mrms/): a picture of the whole country every two minutes. [`Grib`](src/main/java/demo/rain/Grib.java) reads it, and [`Radar`](src/main/java/demo/rain/Radar.java) makes squares of about 4 km.
2. **The kernel** in [`Drift`](src/main/java/demo/rain/Drift.java) takes 6,050 places of the map and tries 289 ways to push the old rain onto the new. The best way says where the rain goes.
3. **"The rain keeps moving"** is already a decent forecast. But rain also grows, fades and breaks up, and nobody can say exactly where.
4. **So the network does not give one answer.** [`Futures`](src/main/java/demo/rain/Futures.java) starts from eight kinds of noise, and in 16 steps the network turns each into a different, possible hour. This is called flow matching. One best answer would be a blur.
5. **The page** draws clouds with WebGL. How high they are shows how hard it rains; it is not their real height.

On an RTX 4090, eight futures take about 0.16 s. In the browser it is about 0.2 s, because the page draws on the same GPU.

## How good is it?

The network was trained on 23 days, and tested on 300 rainy places from 5 other days. The numbers are for all six pictures of the next hour, except the first two columns.

| | Error after 10 min | Error after 60 min | Error of the chance of rain, from 1 mm an hour | The same, from 5 mm an hour |
|---|---:|---:|---:|---:|
| Nothing changes | 0.450 | 0.774 | 0.1293 | 0.0316 |
| The rain keeps moving | 0.300 | 0.631 | 0.0985 | 0.0244 |
| The rain keeps moving, in eight ways | 0.214 | 0.384 | 0.0711 | 0.0174 |
| **The network, eight futures** | **0.203** | **0.365** | **0.0649** | **0.0163** |

Lower is better. The first two columns are the CRPS in mm an hour, which for a single forecast is its mean error. The other two are the Brier score.

**Look at the third row.** These measures punish a forecast that cannot say "perhaps", so beating the first two rows is easy. The third row can say it: it is the moving rain with small random errors in speed and strength, whose size was chosen on training days. The network is about 5% better than that, not twice as good.

It also has limits. For heavy rain, from 5 mm an hour, its best guess of where it falls is hardly better than the moving rain (overlap 0.323 against 0.319 for the best simple forecast). The mean of the eight futures after 10 minutes is no better than "keeps moving" either (0.298 against 0.300). And it knows only rain: no wind, no temperature, no mountains.

**It is a demo, not a weather service.** For decisions, use the [National Weather Service](https://www.weather.gov).

## Train it yourself

[`Archive`](src/main/java/demo/rain/Archive.java) downloads days, [`Training`](src/main/java/demo/rain/Training.java) trains the network, and [`Score`](src/main/java/demo/rain/Score.java) compares it with the simple forecasts. None of them is needed to run the demo.

## Tests

`./mvnw package` runs them, on the GPU. They check the kernel with rain that moves by a known way, the network on the GPU against plain Java, and that the eight futures beat both simple forecasts for the storms on the page.

## Data and license

- The radar: NOAA Multi-Radar/Multi-Sensor System (MRMS), accessed in December 2026 from the [Registry of Open Data on AWS](https://registry.opendata.aws/noaa-mrms-pds). It is open to the public. The storms in this repository are made from it: averaged to larger squares and packed. NOAA does not endorse this demo.
- The map: [Natural Earth](https://www.naturalearthdata.com), public domain.
- The code and the network: [Apache License 2.0](LICENSE).

See also [Shape the Wind](https://github.com/mikepapadim/shape-the-wind): the wind around what you draw.
