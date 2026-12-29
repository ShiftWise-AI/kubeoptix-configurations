#!/bin/sh
set -eu

data=$1
directory="${data}/configuration"
test ! -L "${data}"
test -d "${data}" && test -r "${data}" && test -x "${data}"
test ! -L "${directory}"
if test -e "${directory}"; then
  test -d "${directory}" && test -r "${directory}" && test -x "${directory}"
  test ! -e "${directory}/settings.xml" && test ! -L "${directory}/settings.xml"
fi
