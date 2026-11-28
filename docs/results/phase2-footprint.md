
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
| 1.000 | 286 ms | 101,2 MiB | 101,1 MiB | 101,2 MiB | 106.060 B |
| 10.000 | 2.168 ms | 1.011,6 MiB | 1.011,5 MiB | 1.011,5 MiB | 106.060 B |
| 50.000 | 11.550 ms | 5.058,1 MiB | 5.057,4 MiB | 5.057,4 MiB | 106.060 B |

## Dataset plausibility (DatasetSpec.benchmark(); city, ski and beach destinations, 300 searches each)

### 3 nights, A2
searches=900 hotelSearches=195000 withOption=75,8% avgNight=78,27 EUR
  NONE                64,19%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           1,86%
  CAPACITY            12,27%
  CLOSED_TO_ARRIVAL    0,74%
  MIN_STAY             8,50%
  RELEASE              4,10%
  NO_ALLOTMENT         8,34%
  NOT_FOR_SALE         0,00%

### 3 nights, A2C2
searches=900 hotelSearches=195000 withOption=77,3% avgNight=143,46 EUR
  NONE                37,46%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           1,82%
  CAPACITY            49,09%
  CLOSED_TO_ARRIVAL    0,45%
  MIN_STAY             4,63%
  RELEASE              2,06%
  NO_ALLOTMENT         4,49%
  NOT_FOR_SALE         0,00%

### 3 nights, A3
searches=900 hotelSearches=195000 withOption=76,2% avgNight=129,78 EUR
  NONE                36,87%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           1,86%
  CAPACITY            49,07%
  CLOSED_TO_ARRIVAL    0,50%
  MIN_STAY             4,85%
  RELEASE              1,98%
  NO_ALLOTMENT         4,87%
  NOT_FOR_SALE         0,00%

### 7 nights, A2
searches=900 hotelSearches=195000 withOption=73,5% avgNight=78,27 EUR
  NONE                61,02%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           3,48%
  CAPACITY            12,06%
  CLOSED_TO_ARRIVAL    0,75%
  MIN_STAY             0,00%
  RELEASE              5,39%
  NO_ALLOTMENT        17,29%
  NOT_FOR_SALE         0,00%

### 7 nights, A2C2
searches=900 hotelSearches=195000 withOption=74,6% avgNight=142,08 EUR
  NONE                35,57%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           3,57%
  CAPACITY            48,22%
  CLOSED_TO_ARRIVAL    0,35%
  MIN_STAY             0,00%
  RELEASE              3,02%
  NO_ALLOTMENT         9,27%
  NOT_FOR_SALE         0,00%

### 7 nights, A3
searches=900 hotelSearches=195000 withOption=73,4% avgNight=129,35 EUR
  NONE                34,91%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           3,55%
  CAPACITY            48,22%
  CLOSED_TO_ARRIVAL    0,59%
  MIN_STAY             0,00%
  RELEASE              3,11%
  NO_ALLOTMENT         9,62%
  NOT_FOR_SALE         0,00%

### 14 nights, A2
searches=900 hotelSearches=195000 withOption=65,8% avgNight=75,19 EUR
  NONE                54,09%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           6,29%
  CAPACITY            11,71%
  CLOSED_TO_ARRIVAL    0,99%
  MIN_STAY             0,00%
  RELEASE              6,04%
  NO_ALLOTMENT        20,88%
  NOT_FOR_SALE         0,00%

### 14 nights, A2C2
searches=900 hotelSearches=195000 withOption=63,9% avgNight=139,47 EUR
  NONE                29,88%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           6,22%
  CAPACITY            46,89%
  CLOSED_TO_ARRIVAL    0,66%
  MIN_STAY             0,00%
  RELEASE              3,10%
  NO_ALLOTMENT        13,25%
  NOT_FOR_SALE         0,00%

### 14 nights, A3
searches=900 hotelSearches=195000 withOption=66,2% avgNight=126,12 EUR
  NONE                31,11%
  OUT_OF_HORIZON       0,00%
  STOP_SALES           6,39%
  CAPACITY            46,80%
  CLOSED_TO_ARRIVAL    0,42%
  MIN_STAY             0,00%
  RELEASE              2,97%
  NO_ALLOTMENT        12,30%
  NOT_FOR_SALE         0,00%

