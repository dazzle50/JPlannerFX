/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan.tasks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

import rjc.jplanner.plan.resources.Resources;
import rjc.table.Utils;

/*************************************************************************************************/
/************************* Resources assigned to single task within plan *************************/
/*************************************************************************************************/

public class TaskResources
{
  private static final int     MAX_QUANTITY100 = 9999999;                                    // 99999.99 units
  private static final Pattern DIGITS          = Pattern.compile( "\\d+" );                  // unsigned integer digits
  private static final String  UNIT_RANGE      = "Use a quantity from 0 to 99999.99 units."; // unit range guidance
  private static final String  PERCENT_RANGE   = "Use a whole percentage from 0% to 100%.";  // percentage range guidance

  // syntax used to express the quantity for a resource tag
  public enum QuantityMode
  {
    DEFAULT, UNITS, PERCENT, ALL_AVAILABLE
  }

  // quantity is in hundredths of a unit for unit requests and whole percent for percentage requests
  public record Assignment( String tag, QuantityMode mode, int quantity )
  {
  }

  private Assignment[] m_assignments; // assignments in tag entry order

  /******************************************* parse *********************************************/
  public static TaskResources parse( String text, Resources resources )
  {
    // parse and combine assignments in tag entry order
    return parse( text, resources, Set.of(), null );
  }

  /******************************************* parse *********************************************/
  public static TaskResources parse( String text, Resources resources, Set<String> ambiguousTags,
      BiConsumer<String, String> rejected )
  {
    // let storage report a rejected token while keeping independent requests
    if ( resources == null )
      throw new IllegalArgumentException( "Resources cannot be null when parsing task resources" );

    // no task resource text is represented by null
    if ( text == null || text.isBlank() )
      return null;

    var assignments = new LinkedHashMap<String, Assignment>();
    for ( var part : text.split( "," ) )
      try
      {
        parsePart( assignments, part, resources, ambiguousTags );
      }
      catch ( IllegalArgumentException failure )
      {
        if ( rejected == null )
          throw failure;
        rejected.accept( part.trim(), failure.getMessage() );
      }

    return fromAssignments( assignments );
  }

  /***************************************** parsePart ******************************************/
  private static void parsePart( Map<String, Assignment> assignments, String part, Resources resources,
      Set<String> ambiguousTags )
  {
    // add a new assignment or combine it with the earlier request for the same tag
    if ( part.isBlank() )
      return;

    var parsed = parseAssignment( part );
    if ( parsed.tag().isBlank() )
      throw new IllegalArgumentException( "Missing resource tag" );
    if ( ambiguousTags.contains( parsed.tag() ) )
      throw new IllegalArgumentException( "Saved resource tag has ambiguous membership: " + parsed.tag() );
    if ( resources.findByTag( parsed.tag() ).isEmpty() )
      throw new IllegalArgumentException( "Unknown resource tag: " + parsed.tag() );

    var existing = assignments.get( parsed.tag() );
    if ( existing == null )
      assignments.put( parsed.tag(), parsed );
    else
      assignments.put( parsed.tag(), combine( existing, parsed ) );
  }

  /************************************** parseAssignment ***************************************/
  private static Assignment parseAssignment( String part )
  {
    // decode the tag and quantity before checking resource identities
    var text = part.trim();
    var open = text.indexOf( '[' );
    var close = text.indexOf( ']' );

    if ( open < 0 && close < 0 )
      return new Assignment( Utils.clean( text ), QuantityMode.DEFAULT, 100 );

    if ( open < 0 || close < open || close != text.length() - 1 || text.indexOf( '[', open + 1 ) >= 0 )
      throw new IllegalArgumentException( "Invalid resource assignment '" + text + "' incorrect square brackets" );

    var tag = Utils.clean( text.substring( 0, open ) );
    var quantity = Utils.clean( text.substring( open + 1, close ) );
    if ( quantity.isBlank() )
      throw new IllegalArgumentException(
          "Missing resource quantity in '" + text + "' (enter units, whole percentage, or 'all' inside the brackets)" );

    if ( quantity.equalsIgnoreCase( "all" ) )
      return new Assignment( tag, QuantityMode.ALL_AVAILABLE, 0 );

    if ( quantity.endsWith( "%" ) )
      return new Assignment( tag, QuantityMode.PERCENT, parsePercentQuantity( quantity ) );

    return new Assignment( tag, QuantityMode.UNITS, parseNumberQuantity( quantity ) );
  }

  /************************************ parseNumberQuantity *************************************/
  private static int parseNumberQuantity( String text )
  {
    // validate each part of the decimal before converting it to hundredths
    if ( text.startsWith( "-" ) )
      throw new IllegalArgumentException( "Resource quantity '" + text + "' cannot be negative" );

    int decimal = text.indexOf( '.' );
    String wholeDigits = decimal < 0 ? text : text.substring( 0, decimal );
    String fraction = decimal < 0 ? "0" : text.substring( decimal + 1 );

    if ( fraction.isEmpty() )
      throw new IllegalArgumentException( "Resource quantity '" + text + "' needs digits after the decimal point" );
    if ( ( !wholeDigits.isEmpty() && !DIGITS.matcher( wholeDigits ).matches() )
        || !DIGITS.matcher( fraction ).matches() )
      throw new IllegalArgumentException( "Invalid resource quantity '" + text + "'" );
    if ( fraction.length() > 2 )
      throw new IllegalArgumentException( "Resource quantity '" + text + "' has more than two decimal places" );

    try
    {
      int whole = wholeDigits.isEmpty() ? 0 : Integer.parseInt( wholeDigits );
      int fraction100 = Integer.parseInt( fraction );
      if ( fraction.length() == 1 )
        fraction100 *= 10;
      return checkRange( whole * 100L + fraction100, text );
    }
    catch ( NumberFormatException exception )
    {
      throw new IllegalArgumentException( "Resource quantity out of range for '" + text + "'. " + UNIT_RANGE,
          exception );
    }
  }

  /************************************ parsePercentQuantity ************************************/
  private static int parsePercentQuantity( String text )
  {
    // restrict whole percentages to the full configured capacity
    var number = text.substring( 0, text.length() - 1 );
    if ( number.startsWith( "-" ) )
      throw new IllegalArgumentException( "Resource percentage '" + text + "' cannot be negative" );
    if ( !DIGITS.matcher( number ).matches() )
      throw new IllegalArgumentException( "Invalid resource percentage '" + text + "'. " + PERCENT_RANGE );

    try
    {
      int percent = Integer.parseInt( number );
      if ( percent > 100 )
        throw new IllegalArgumentException( "Resource percentage out of range for '" + text + "'. " + PERCENT_RANGE );

      return percent;
    }
    catch ( NumberFormatException exception )
    {
      throw new IllegalArgumentException( "Resource percentage out of range for '" + text + "'. " + PERCENT_RANGE,
          exception );
    }
  }

  /**************************************** checkRange ******************************************/
  private static int checkRange( long quantity100, String text )
  {
    // apply the same unit limit to both entered and combined quantities
    if ( quantity100 < 0 || quantity100 > MAX_QUANTITY100 )
      throw new IllegalArgumentException( "Resource quantity out of range for '" + text + "'. " + UNIT_RANGE );

    return (int) quantity100;
  }

  /****************************************** combine *******************************************/
  private static Assignment combine( Assignment first, Assignment second )
  {
    // combine identical tags without mixing quantities with different capacity bases
    if ( first.mode() == QuantityMode.ALL_AVAILABLE && second.mode() == QuantityMode.ALL_AVAILABLE )
      return first;

    if ( first.mode() == QuantityMode.ALL_AVAILABLE || second.mode() == QuantityMode.ALL_AVAILABLE )
      throw new IllegalArgumentException( "Cannot combine all-available and explicit quantities for: " + first.tag() );

    int quantity = first.quantity() + second.quantity();
    if ( first.mode() == QuantityMode.PERCENT || second.mode() == QuantityMode.PERCENT )
    {
      if ( first.mode() != second.mode() )
        throw new IllegalArgumentException( "Cannot combine unit and percentage quantities for: " + first.tag() );

      if ( quantity > 100 )
        throw new IllegalArgumentException(
            "Combined resource percentage for '" + first.tag() + "' cannot exceed 100%" );

      return new Assignment( first.tag(), QuantityMode.PERCENT, quantity );
    }

    return new Assignment( first.tag(), QuantityMode.UNITS, checkRange( quantity, first.tag() ) );
  }

  /******************************************* size **********************************************/
  public int size()
  {
    return m_assignments == null ? 0 : m_assignments.length;
  }

  /**************************************** assignments *****************************************/
  public List<Assignment> assignments()
  {
    // return a snapshot so callers cannot change the stored requests
    if ( m_assignments == null )
      return List.of();

    var list = new ArrayList<Assignment>( m_assignments.length );

    for ( var assignment : m_assignments )
      list.add( assignment );

    return list;
  }

  /**************************************** replaceTag ******************************************/
  public TaskResources replaceTag( String oldTag, String newTag )
  {
    // replace the tag while preserving its quantity mode and combining any matching requests
    if ( oldTag == null || oldTag.isBlank() || newTag == null || newTag.isBlank() || m_assignments == null )
      return this;

    if ( !containsTag( oldTag ) )
      return this;

    var assignments = new LinkedHashMap<String, Assignment>();

    for ( var assignment : m_assignments )
    {
      var tag = assignment.tag().equals( oldTag ) ? newTag : assignment.tag();
      var mapped = new Assignment( tag, assignment.mode(), assignment.quantity() );
      var existing = assignments.get( tag );

      if ( existing == null )
        assignments.put( tag, mapped );
      else
        assignments.put( tag, combine( existing, mapped ) );
    }

    return fromAssignments( assignments );
  }

  /***************************************** removeTag ******************************************/
  public TaskResources removeTag( String tag )
  {
    // remove the matching request and retain the order of the remaining tags
    if ( tag == null || tag.isBlank() || m_assignments == null )
      return this;

    var assignments = new LinkedHashMap<String, Assignment>();
    boolean changed = false;

    for ( var assignment : m_assignments )
      if ( assignment.tag().equals( tag ) )
        changed = true;
      else
        assignments.put( assignment.tag(), assignment );

    return changed ? fromAssignments( assignments ) : this;
  }

  /**************************************** containsTag *****************************************/
  public boolean containsTag( String tag )
  {
    if ( tag == null || m_assignments == null )
      return false;

    for ( var assignment : m_assignments )
      if ( assignment.tag().equals( tag ) )
        return true;

    return false;
  }

  /************************************** fromAssignments ***************************************/
  private static TaskResources fromAssignments( LinkedHashMap<String, Assignment> assignments )
  {
    // store the requests in tag order, or represent an empty cell with null
    if ( assignments.isEmpty() )
      return null;

    var taskResources = new TaskResources();
    taskResources.m_assignments = assignments.values().toArray( new Assignment[0] );
    return taskResources;
  }

  /****************************************** toString *******************************************/
  @Override
  public String toString()
  {
    var sj = new StringJoiner( ", " );
    if ( m_assignments != null )
      for ( var assignment : m_assignments )
        sj.add( assignmentToString( assignment ) );

    return sj.toString();
  }

  /************************************** assignmentToString ************************************/
  private static String assignmentToString( Assignment assignment )
  {
    // keep the quantity mode when displaying or saving the assignment
    return switch ( assignment.mode() )
    {
      case DEFAULT -> assignment.tag();
      case UNITS -> assignment.tag() + "[" + formatNumber( assignment.quantity() ) + "]";
      case PERCENT -> assignment.tag() + "[" + assignment.quantity() + "%]";
      case ALL_AVAILABLE -> assignment.tag() + "[all]";
    };
  }

  /**************************************** formatNumber ****************************************/
  private static String formatNumber( int quantity100 )
  {
    var whole = quantity100 / 100;
    var fraction = quantity100 % 100;

    if ( fraction == 0 )
      return Integer.toString( whole );
    if ( fraction % 10 == 0 )
      return whole + "." + fraction / 10;
    if ( fraction < 10 )
      return whole + ".0" + fraction;
    return whole + "." + fraction;
  }

}
