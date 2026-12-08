# Da Fit weather: the city search is dead, set the city by hand

*Why "Enter city, zip code" returns nothing, and how to give the app a city
without updating it.*

## Symptom

The weather card is empty and the city picker ("Enter city, zip code") shows an
empty result list for any query. Nothing to push to the watch.

## Cause — two separate things, easy to conflate

1. **City search** (`com.crrepa.band.my.device.setting.citysearch.NetCitySearchActivity`)
   calls Yahoo:

   ```
   https://www.yahoo.com/news/_tdnews/api/resource/WeatherSearch;text={city}?bkt=fp-US-en-US-def&device=desktop
   ```

   Yahoo retired that endpoint. Measured from the phone: **HTTP 403 Forbidden**
   (also with a browser User-Agent). So the list comes back empty.

2. **The offline list** (`LocalCitySearchActivity`) reads `assets/cncity.txt`,
   which is **97 Chinese cities only** — no Europe, no Poland.

Together: there is no way to choose a non-Chinese city from the UI.

## But the weather *data* path still works

Only the **search** was Yahoo. The actual fetch is **OpenWeather** (current +
7-day forecast) and it is alive. Once a `LOCATION_CITY` row exists, the app pulls
weather normally — the search was never on the data path.

## Fix — write the city row yourself

Choosing a city in the search screen does exactly one thing: insert a
`LOCATION_CITY` row (`type = 2` = Google). Do that by hand:

```sh
sudo /system/bin/am force-stop com.crrepa.band.dafit
sudo sqlite3 /data/data/com.crrepa.band.dafit/databases/crrepa-db \
  "delete from LOCATION_CITY;
   insert into LOCATION_CITY (_id,CITY,COUNTRY,LATITUDE,LONGITUDE,WOEID,TYPE)
   values (1,'Lisbon','Portugal',38.7223,-9.1393,0,2);"
sudo /system/bin/am start -n com.crrepa.band.dafit/com.crrepa.band.my.SplashActivity
```

- **`force-stop` first.** greenDAO keeps the row in memory; editing the file under
  a running app gets overwritten on the next write.
- **`start` after.** The app fetches on launch and fills `WEATHER`.
- Coordinates are just the city's; `WOEID` is a Yahoo leftover OpenWeather ignores,
  so `0` is fine.

Check it landed:

```sh
sudo sqlite3 /data/data/com.crrepa.band.dafit/databases/crrepa-db \
  "select _id,CITY,FORECAST,substr(WEATHER,1,80) from WEATHER;"
# 1|lisbon|1|{"cnt":7,"cod":"200","list":[{"dt":…     <- 7-day forecast
# 2|lisbon|0|{"base":"stations","cod":200,…"temp":…   <- current conditions
```

## Schema

```
LOCATION_CITY (_id, CITY, COUNTRY, LATITUDE, LONGITUDE, WOEID, TYPE)
    TYPE    1 = AMAP, 2 = GOOGLE   (the network search writes 2)
    WOEID   Yahoo leftover; OpenWeather ignores it -> 0 is fine

WEATHER (_id, CITY, DATE, WEATHER, FORECAST)
    FORECAST  0 = current, 1 = 7-day
    CITY      lowercased (it echoes the OpenWeather query)
```

## Notes

- **No app update needed** — deliberately. Newer Da Fit builds add unrelated ad /
  pseudo-feature bloat, and the fix here is a database row, not a new APK.
- The app pushes the weather to the watch when it next syncs settings.
- If the row is later replaced by an in-app search, it will be replaced by
  *nothing* (the search is dead), so re-run the insert.

See also [`sensor-data.md`](./sensor-data.md) for the other half of the app's
database — what it stores from the watch, and at what resolution.
