# Smart Parking street maps

The Athens and Thessaloniki extracts contain street lines, buildings, water, parks and place labels derived from OpenStreetMap. The data is © OpenStreetMap contributors and is distributed under the Open Database License 1.0. [Attribution and licence](https://www.openstreetmap.org/copyright) · [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/).

The source was the OpenFreeMap planet release `20261115_080022_pt`, using the OpenMapTiles schema. [OpenFreeMap](https://openfreemap.org/) · [OpenMapTiles](https://openmaptiles.org/).

Each gzip-compressed TSV contains a feature type, an optional label and space-separated x,y points. Coordinates are global Web Mercator pixels at zoom 16. These neighbourhood extracts ship with the application so opening or moving the map makes no external tile requests.
