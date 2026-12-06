#!/usr/bin/env python3
"""Procedural, non-looping Crystal Bloom sound design. Uses only Python stdlib."""
import math, os, random, struct, sys, wave

RATE = 22050
TAU = math.tau

def smooth(a, b, x):
    q = max(0.0, min(1.0, (x-a)/(b-a)))
    return q*q*(3.0-2.0*q)

def synth(kind, duration, out_path):
    rng = random.Random({"wake":17,"bloom":29,"resonance":43,"shatter":71,
                         "punch1":101,"punch2":211,"punch3":307}[kind])
    count = int(RATE * duration)
    lp = 0.0
    peaks = []
    if kind == "resonance":
        # Irregular, individually shaped surges; deliberately not a repeated sample.
        peaks = [(2.2,0.9,47),(7.4,0.7,58),(13.6,1.1,43),(20.1,0.8,64),
                 (26.8,1.2,51),(34.5,0.9,39),(42.0,1.1,56),(49.5,0.8,45),(53.0,0.6,62)]
    elif kind == "shatter":
        peaks = [(0.08,1.0,36),(0.45,0.7,180),(0.9,0.55,260),(1.7,0.65,330),
                 (2.8,0.5,410),(4.1,0.4,230),(6.0,0.35,150),(8.8,0.28,120)]
    elif kind.startswith("punch"):
        peaks = [(0.025,1.0, {"punch1":52,"punch2":67,"punch3":43}[kind]),
                 (0.22,0.55, {"punch1":280,"punch2":420,"punch3":190}[kind])]
    elif kind == "bloom":
        peaks = [(0.08,0.9,58),(0.32,0.7,220),(1.1,0.6,310),(2.4,0.5,430)]
    else:
        peaks = [(1.1,0.5,45),(4.7,0.65,62),(6.0,0.8,55)]

    with wave.open(out_path, "wb") as wav:
        wav.setnchannels(2); wav.setsampwidth(2); wav.setframerate(RATE)
        frames = bytearray()
        for i in range(count):
            t = i / RATE
            n = rng.uniform(-1.0, 1.0)
            lp += 0.018 * (n - lp)
            hiss = n - lp
            value = 0.0

            if kind == "resonance":
                progress = t / duration
                rise = 0.22 + 0.78 * smooth(0.0, 0.92, progress)
                breathe = 0.78 + 0.22 * math.sin(TAU * (0.055*t) + 0.4)
                value += rise * breathe * (
                    0.20*math.sin(TAU*(42.0+3.0*math.sin(t*0.13))*t) +
                    0.12*math.sin(TAU*(56.0+4.0*math.sin(t*0.09+1.0))*t) +
                    0.055*math.sin(TAU*83.0*t))
                # Glassy, harmonic resonance with slow drifting pitch, not a whistle.
                drift = 1.0 + 0.025*math.sin(t*0.21) + 0.012*math.sin(t*0.53)
                value += rise * (0.055*math.sin(TAU*174.6*drift*t) +
                                 0.040*math.sin(TAU*261.6*drift*t+0.7) +
                                 0.025*math.sin(TAU*392.0*drift*t+1.8))
                value += rise * (0.035 + 0.035*progress) * hiss
                value += 0.018 * math.sin(TAU*(118.0+22.0*math.sin(t*0.17))*t)
                if t > 42.0:
                    value *= 1.0 + 0.24*smooth(42.0,54.0,t)
                value *= 1.0 - smooth(52.0,55.0,t)

            elif kind == "wake":
                env = math.sin(math.pi * min(0.999, t/duration)) ** 0.75
                sweep = 115.0 + 250.0*smooth(0.0,6.2,t)
                value += env*(0.22*math.sin(TAU*42*t) + 0.12*math.sin(TAU*sweep*t))
                value += env*0.12*hiss + env*0.05*math.sin(TAU*620.0*t)
                value += 0.22*math.exp(-((t-5.85)/0.55)**2)*math.sin(TAU*(95+90*(t-5.85))*t)

            elif kind == "bloom":
                attack = math.exp(-t*2.0)
                rise = smooth(0.0,5.8,t)
                value += 0.42*attack*math.sin(TAU*(48+120*math.exp(-t*4))*t)
                value += 0.16*math.sin(TAU*(220+190*rise)*t)*math.exp(-t*0.42)
                value += 0.10*math.sin(TAU*(330+260*rise)*t+0.6)*math.exp(-t*0.55)
                value += 0.08*hiss*math.exp(-t*0.7)
                value += 0.12*math.sin(TAU*523.25*t)*math.exp(-((t-2.0)/1.8)**2)

            elif kind == "shatter":
                value += 0.36*math.sin(TAU*(38+10*math.sin(t*0.4))*t)*math.exp(-t*0.24)
                value += 0.13*hiss*math.exp(-t*0.65)
                for j, (when, amp, freq) in enumerate(peaks):
                    dt = t-when
                    if dt >= 0:
                        decay = math.exp(-dt*(2.0 if j < 2 else 1.25))
                        sweep = freq*(1.0 + 0.20*math.exp(-dt*3.0))
                        value += amp*0.18*decay*math.sin(TAU*sweep*dt)
                value *= 1.0 - smooth(duration-2.0,duration,t)

            elif kind.startswith("punch"):
                when, amp, freq = peaks[0]
                dt = t-when
                if dt >= 0:
                    value += 0.48*amp*math.exp(-dt*4.8)*math.sin(TAU*(freq*(1+0.32*math.exp(-dt*7)))*dt)
                    value += 0.18*math.exp(-dt*2.4)*math.sin(TAU*(freq*3.1)*dt)
                _, amp2, freq2 = peaks[1]
                dt2 = t-0.10
                if dt2 >= 0:
                    value += 0.12*amp2*math.exp(-dt2*1.8)*(
                        math.sin(TAU*freq2*dt2)+0.45*math.sin(TAU*(freq2*1.49)*dt2))
                value += 0.045*hiss*math.exp(-t*2.3)
                value *= 1.0 - smooth(duration-0.65,duration,t)

            # Add the irregular low impacts to the long resonant bed and shatter.
            if kind in ("resonance","shatter"):
                for when, amp, freq in peaks:
                    dt = t-when
                    if 0.0 <= dt <= 2.8:
                        decay = math.exp(-dt*(2.1 if kind=="resonance" else 1.4))
                        pitch = freq*(1.0 + 0.16*math.exp(-dt*2.8))
                        value += amp*0.13*decay*math.sin(TAU*pitch*dt)
                        value += amp*0.025*decay*hiss

            value = math.tanh(value*1.35) * 0.82
            pan = 0.10*math.sin(t*0.19 + 0.7)
            left = max(-1.0,min(1.0,value*(0.94-pan)))
            right = max(-1.0,min(1.0,value*(0.94+pan)))
            frames += struct.pack("<hh", int(left*32767), int(right*32767))
            if len(frames) >= 65536:
                wav.writeframesraw(frames); frames.clear()
        if frames: wav.writeframesraw(frames)

def main():
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    specs = [("wake",7.3),("bloom",6.7),("resonance",55.0),("shatter",16.95),
             ("punch1",2.75),("punch2",2.75),("punch3",2.75)]
    for name, duration in specs:
        synth(name,duration,os.path.join(out,name+".wav"))
        print(f"Generated {name}: {duration:.2f}s")

if __name__ == "__main__":
    main()
