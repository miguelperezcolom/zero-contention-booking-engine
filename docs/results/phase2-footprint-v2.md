
## Machine

CPU      : Apple M3 Max (14 logical cores)
RAM      : 36 GiB
OS       : Mac OS X 15.6.1 aarch64
JVM      : OpenJDK 64-Bit Server VM 26.0.2 (Homebrew)
GC       : PS MarkSweep, PS Scavenge
Flags    : -Xms10g -Xmx10g -XX:+UseParallelGC -Djol.magicFieldOffset=true -XX:+EnableDynamicAgentLoading -Djdk.attach.allowAttachSelf=true
Max heap : 9813 MiB

## Memory footprint (8 rooms x 4 boards x 365 days)

| hotels | generation | analytical | JOL (retained) | heap delta | per hotel (JOL) |
|-------:|-----------:|-----------:|---------------:|-----------:|----------------:|
| 1.000 | 1.390 ms | 51,7 MiB | 51,7 MiB | 51,8 MiB | 54.188 B |
| 10.000 | 11.338 ms | 525,5 MiB | 525,0 MiB | 525,0 MiB | 55.051 B |
| 50.000 | 55.977 ms | 2.638,7 MiB | 2.636,1 MiB | 2.636,1 MiB | 55.281 B |

## Dataset plausibility (DatasetSpec.benchmark(); city, ski and beach destinations, 300 searches each)

### 3 nights, A2
searches=900 hotelSearches=195000 withOption=72,6% avgNight=73,65 EUR
  NONE                30,17%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           1,90%
  OCCUPANCY           36,80%
  NO_INVENTORY        12,81%
  PLAN_NOT_SOLD       15,08%
  CLOSED               0,04%
  CLOSED_TO_ARRIVAL    0,15%
  CLOSED_TO_DEPARTURE   0,02%
  LENGTH_OF_STAY       1,40%
  ADVANCE              1,63%
  NOT_FOR_SALE         0,00%

### 3 nights, A2C2
searches=900 hotelSearches=195000 withOption=74,0% avgNight=139,12 EUR
  NONE                24,78%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           1,89%
  OCCUPANCY           49,07%
  NO_INVENTORY        10,16%
  PLAN_NOT_SOLD       11,65%
  CLOSED               0,02%
  CLOSED_TO_ARRIVAL    0,18%
  CLOSED_TO_DEPARTURE   0,01%
  LENGTH_OF_STAY       1,16%
  ADVANCE              1,08%
  NOT_FOR_SALE         0,00%

### 3 nights, A3
searches=900 hotelSearches=195000 withOption=72,6% avgNight=123,14 EUR
  NONE                24,06%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           1,92%
  OCCUPANCY           49,06%
  NO_INVENTORY        11,02%
  PLAN_NOT_SOLD       11,34%
  CLOSED               0,04%
  CLOSED_TO_ARRIVAL    0,12%
  CLOSED_TO_DEPARTURE   0,01%
  LENGTH_OF_STAY       1,24%
  ADVANCE              1,19%
  NOT_FOR_SALE         0,00%

### 7 nights, A2
searches=900 hotelSearches=195000 withOption=70,9% avgNight=76,28 EUR
  NONE                27,67%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           3,59%
  OCCUPANCY           36,17%
  NO_INVENTORY        17,66%
  PLAN_NOT_SOLD       13,36%
  CLOSED               0,03%
  CLOSED_TO_ARRIVAL    0,07%
  CLOSED_TO_DEPARTURE   0,01%
  LENGTH_OF_STAY       0,00%
  ADVANCE              1,43%
  NOT_FOR_SALE         0,00%

### 7 nights, A2C2
searches=900 hotelSearches=195000 withOption=67,9% avgNight=145,04 EUR
  NONE                21,65%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           3,49%
  OCCUPANCY           48,28%
  NO_INVENTORY        15,41%
  PLAN_NOT_SOLD        9,93%
  CLOSED               0,04%
  CLOSED_TO_ARRIVAL    0,10%
  CLOSED_TO_DEPARTURE   0,01%
  LENGTH_OF_STAY       0,00%
  ADVANCE              1,08%
  NOT_FOR_SALE         0,00%

### 7 nights, A3
searches=900 hotelSearches=195000 withOption=70,1% avgNight=124,41 EUR
  NONE                22,59%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           3,52%
  OCCUPANCY           48,26%
  NO_INVENTORY        13,48%
  PLAN_NOT_SOLD       10,87%
  CLOSED               0,03%
  CLOSED_TO_ARRIVAL    0,09%
  CLOSED_TO_DEPARTURE   0,01%
  LENGTH_OF_STAY       0,00%
  ADVANCE              1,14%
  NOT_FOR_SALE         0,00%

### 14 nights, A2
searches=900 hotelSearches=195000 withOption=65,0% avgNight=73,93 EUR
  NONE                25,26%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           6,36%
  OCCUPANCY           35,15%
  NO_INVENTORY        21,06%
  PLAN_NOT_SOLD       10,86%
  CLOSED               0,02%
  CLOSED_TO_ARRIVAL    0,08%
  CLOSED_TO_DEPARTURE   0,00%
  LENGTH_OF_STAY       0,00%
  ADVANCE              1,21%
  NOT_FOR_SALE         0,00%

### 14 nights, A2C2
searches=900 hotelSearches=195000 withOption=64,3% avgNight=132,37 EUR
  NONE                21,25%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           6,28%
  OCCUPANCY           46,89%
  NO_INVENTORY        14,64%
  PLAN_NOT_SOLD       10,02%
  CLOSED               0,01%
  CLOSED_TO_ARRIVAL    0,03%
  CLOSED_TO_DEPARTURE   0,00%
  LENGTH_OF_STAY       0,00%
  ADVANCE              0,88%
  NOT_FOR_SALE         0,00%

### 14 nights, A3
searches=900 hotelSearches=195000 withOption=62,5% avgNight=118,80 EUR
  NONE                20,66%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           6,23%
  OCCUPANCY           46,92%
  NO_INVENTORY        15,71%
  PLAN_NOT_SOLD        9,41%
  CLOSED               0,02%
  CLOSED_TO_ARRIVAL    0,08%
  CLOSED_TO_DEPARTURE   0,00%
  LENGTH_OF_STAY       0,00%
  ADVANCE              0,97%
  NOT_FOR_SALE         0,00%

