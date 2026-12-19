class Pack {
}

class Box {
    int volume(int a) {
        return a * a * a;
    }

    int weighted(int count, int unit) {
        int sum = count * unit;
        int extra = sum / 10;
        return sum + extra;
    }
}
