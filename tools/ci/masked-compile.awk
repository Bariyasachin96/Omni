/\\[[:space:]]*$/ { if (buf == "") start = NR; buf = buf substr($0, 1, length($0) - 1) " "; next }
{
  line = buf $0; n = (buf == "" ? NR : start); buf = ""
  if (line ~ /(^|[;(&|][[:space:]]*|[[:space:]]&&[[:space:]]*)("?\$KOTLINC"?|kotlinc|javac|g\+\+|\bgcc\b|clang)/ && line ~ /\|\|[[:space:]]*true/) print n
}
END { if (buf != "") { if (buf ~ /(^|[;(&|][[:space:]]*)("?\$KOTLINC"?|kotlinc|javac|g\+\+)/ && buf ~ /\|\|[[:space:]]*true/) print start } }
